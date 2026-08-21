import asyncio
import time
from collections import deque
from collections.abc import Callable
from uuid import UUID


class DiagnosticRateLimiter:
    def __init__(
        self,
        max_events: int = 30,
        window_seconds: float = 60.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._max_events = max_events
        self._window_seconds = window_seconds
        self._clock = clock
        self._events: dict[UUID, deque[float]] = {}
        self._lock = asyncio.Lock()

    async def allow(self, terminal_id: UUID) -> bool:
        now = self._clock()
        cutoff = now - self._window_seconds
        async with self._lock:
            events = self._events.setdefault(terminal_id, deque())
            while events and events[0] <= cutoff:
                events.popleft()
            if len(events) >= self._max_events:
                return False
            events.append(now)
            return True


playback_diagnostic_limiter = DiagnosticRateLimiter()


class DiagnosticRetentionGate:
    def __init__(
        self,
        interval_seconds: float = 3600.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._interval_seconds = interval_seconds
        self._clock = clock
        self._last_cleanup: float | None = None
        self._lock = asyncio.Lock()

    async def should_cleanup(self) -> bool:
        now = self._clock()
        async with self._lock:
            if (
                self._last_cleanup is not None
                and now - self._last_cleanup < self._interval_seconds
            ):
                return False
            self._last_cleanup = now
            return True

    async def reset(self) -> None:
        async with self._lock:
            self._last_cleanup = None


playback_diagnostic_retention_gate = DiagnosticRetentionGate()
