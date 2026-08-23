import asyncio
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from sqlalchemy import text

from iptv_api.dependencies import session_factory
from iptv_api.routes.admin_auth import router as admin_auth_router
from iptv_api.routes.admin_content import router as admin_content_router
from iptv_api.routes.admin_publish import router as admin_publish_router
from iptv_api.routes.admin_runtime import router as admin_runtime_router
from iptv_api.routes.admin_recordings import router as admin_recordings_router
from iptv_api.routes.admin_vod import router as admin_vod_router
from iptv_api.routes.terminal import router as terminal_router
from iptv_api.routes.terminal import websocket_router as terminal_websocket_router
from iptv_api.routes.terminal_catchup import router as terminal_catchup_router
from iptv_api.services.mediamtx import MediaMtxClient
from iptv_api.services.recording_coordinator import RecordingCoordinator
from iptv_api.services.recordings import RecordingManagerClient, RecorderControlClient
from iptv_api.services.streams import StreamManager, load_current_stream_specs
from iptv_api.services.ws_hub import WsHub


READINESS_TIMEOUT_SECONDS = 3.0


@asynccontextmanager
async def lifespan(app: FastAPI):
    media_client = MediaMtxClient()
    stream_manager = StreamManager(media_client=media_client)
    recording_coordinator = RecordingCoordinator(
        recorder_control=RecorderControlClient(),
        recording_manager=RecordingManagerClient(),
    )
    app.state.media_client = media_client
    app.state.stream_manager = stream_manager
    app.state.recording_coordinator = recording_coordinator
    app.state.ws_hub = WsHub()
    await asyncio.to_thread(media_client.list_paths)
    async with session_factory() as session:
        specs = await load_current_stream_specs(session)
    await stream_manager.restore(specs)
    await recording_coordinator.start()
    try:
        yield
    finally:
        await recording_coordinator.shutdown()
        await stream_manager.shutdown()

app = FastAPI(title="酒店 IPTV API", version="1.0.0")
app.include_router(admin_auth_router)
app.include_router(admin_content_router)
app.include_router(admin_publish_router)
app.include_router(admin_runtime_router)
app.include_router(admin_recordings_router)
app.include_router(admin_vod_router)
app.include_router(terminal_router)
app.include_router(terminal_catchup_router)
app.include_router(terminal_websocket_router)
app.router.lifespan_context = lifespan


@app.exception_handler(RequestValidationError)
async def validation_error_handler(
    _: Request, exc: RequestValidationError
) -> JSONResponse:
    errors = [
        {
            "type": error["type"],
            "loc": error["loc"],
            "msg": error["msg"],
        }
        for error in exc.errors()
    ]
    return JSONResponse(status_code=422, content={"detail": errors})


@app.get("/health/live")
async def health_live() -> dict[str, str]:
    return {"status": "ok"}


async def check_dependency_readiness() -> dict[str, str]:
    dependencies = {"postgres": "down", "mediamtx": "down"}
    try:
        async def check_postgres() -> None:
            async with session_factory() as session:
                await session.execute(text("SELECT 1"))

        await asyncio.wait_for(check_postgres(), timeout=READINESS_TIMEOUT_SECONDS)
        dependencies["postgres"] = "up"
    except Exception:
        pass
    try:
        await asyncio.wait_for(
            asyncio.to_thread(MediaMtxClient().list_paths),
            timeout=READINESS_TIMEOUT_SECONDS,
        )
        dependencies["mediamtx"] = "up"
    except Exception:
        pass
    return dependencies


@app.get("/health/ready")
async def health_ready() -> JSONResponse:
    dependencies = await check_dependency_readiness()
    ready = all(value == "up" for value in dependencies.values())
    return JSONResponse(
        status_code=200 if ready else 503,
        content={
            "status": "ready" if ready else "not_ready",
            "dependencies": dependencies,
        },
    )
