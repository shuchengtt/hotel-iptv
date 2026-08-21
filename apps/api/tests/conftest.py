from collections.abc import AsyncIterator

import pytest
import pytest_asyncio
from sqlalchemy.engine import make_url
from sqlalchemy.pool import NullPool
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from iptv_api.config import Settings


def require_test_database(database_url: str) -> None:
    database_name = (make_url(database_url).database or "").lower()
    if not database_name.endswith("_test"):
        raise pytest.UsageError(
            "Refusing to run tests against a non-test database; "
            "DATABASE_URL database name must end with '_test'."
        )


def pytest_sessionstart(session: object) -> None:
    require_test_database(Settings().database_url)


@pytest_asyncio.fixture
async def db_session() -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(Settings().database_url, poolclass=NullPool)
    session_factory = async_sessionmaker(engine, expire_on_commit=False)
    async with session_factory() as session:
        try:
            yield session
        finally:
            await session.rollback()
    await engine.dispose()
