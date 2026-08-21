import pytest

from conftest import require_test_database


def test_require_test_database_accepts_explicit_test_database() -> None:
    require_test_database("postgresql+asyncpg://iptv:secret@db:5432/iptv_test")


def test_require_test_database_rejects_non_test_database() -> None:
    for database_name in ("iptv", "latest", "contest"):
        with pytest.raises(pytest.UsageError, match="test database"):
            require_test_database(
                f"postgresql+asyncpg://iptv:secret@db:5432/{database_name}"
            )
