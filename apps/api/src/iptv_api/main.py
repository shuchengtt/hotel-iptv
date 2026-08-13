from fastapi import FastAPI

app = FastAPI(title="酒店 IPTV API", version="1.0.0")


@app.get("/health/live")
async def health_live() -> dict[str, str]:
    return {"status": "ok"}


@app.get("/health/ready")
async def health_ready() -> dict[str, str]:
    return {"status": "ok"}
