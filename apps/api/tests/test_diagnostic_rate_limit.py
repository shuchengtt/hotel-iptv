from uuid import uuid4

import pytest

from iptv_api.services.diagnostic_rate_limit import DiagnosticRateLimiter


@pytest.mark.asyncio
async def test_rate_limiter_rejects_events_over_terminal_limit() -> None:
    now = [100.0]
    limiter = DiagnosticRateLimiter(
        max_events=2, window_seconds=60.0, clock=lambda: now[0]
    )
    terminal_id = uuid4()

    assert await limiter.allow(terminal_id) is True
    assert await limiter.allow(terminal_id) is True
    assert await limiter.allow(terminal_id) is False


@pytest.mark.asyncio
async def test_rate_limiter_resets_after_window_and_isolates_terminals() -> None:
    now = [100.0]
    limiter = DiagnosticRateLimiter(
        max_events=1, window_seconds=60.0, clock=lambda: now[0]
    )
    first_terminal = uuid4()

    assert await limiter.allow(first_terminal) is True
    assert await limiter.allow(uuid4()) is True
    now[0] = 161.0
    assert await limiter.allow(first_terminal) is True
