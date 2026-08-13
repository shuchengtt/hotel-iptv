import asyncio
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from iptv_api.routes.admin_auth import router as admin_auth_router
from iptv_api.routes.admin_content import router as admin_content_router
from iptv_api.routes.admin_publish import router as admin_publish_router
from iptv_api.routes.terminal import router as terminal_router
from iptv_api.routes.terminal import websocket_router as terminal_websocket_router
from iptv_api.dependencies import session_factory
from iptv_api.services.mediamtx import MediaMtxClient
from iptv_api.services.streams import StreamManager, load_current_stream_specs
from iptv_api.services.ws_hub import WsHub


@asynccontextmanager
async def lifespan(app: FastAPI):
    media_client = MediaMtxClient()
    stream_manager = StreamManager(media_client=media_client)
    app.state.stream_manager = stream_manager
    app.state.ws_hub = WsHub()
    await asyncio.to_thread(media_client.list_paths)
    async with session_factory() as session:
        specs = await load_current_stream_specs(session)
    await stream_manager.restore(specs)
    try:
        yield
    finally:
        await stream_manager.shutdown()

app = FastAPI(title="酒店 IPTV API", version="1.0.0")
app.include_router(admin_auth_router)
app.include_router(admin_content_router)
app.include_router(admin_publish_router)
app.include_router(terminal_router)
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


@app.get("/health/ready")
async def health_ready() -> dict[str, str]:
    return {"status": "ok"}
