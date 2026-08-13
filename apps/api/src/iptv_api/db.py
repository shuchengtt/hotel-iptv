from sqlalchemy.ext.asyncio import AsyncEngine, create_async_engine

from iptv_api.config import Settings


settings = Settings()
async_engine: AsyncEngine = create_async_engine(settings.database_url, pool_pre_ping=True)
