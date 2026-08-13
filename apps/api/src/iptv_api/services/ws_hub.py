import asyncio
from collections.abc import Mapping
from typing import Any, Protocol


class JsonConnection(Protocol):
    async def send_json(self, payload: Mapping[str, Any]) -> None: ...

    async def close(self) -> None: ...


class WsHub:
    def __init__(
        self,
        *,
        send_timeout_seconds: float = 5.0,
        close_timeout_seconds: float = 2.0,
        receive_timeout_seconds: float = 90.0,
    ) -> None:
        self._connections: set[JsonConnection] = set()
        self._lock = asyncio.Lock()
        self._broadcast_lock = asyncio.Lock()
        self._send_timeout_seconds = send_timeout_seconds
        self._close_timeout_seconds = close_timeout_seconds
        self.receive_timeout_seconds = receive_timeout_seconds
        self._latest_config_version = 0

    @property
    def connection_count(self) -> int:
        return len(self._connections)

    async def add(self, connection: JsonConnection) -> None:
        async with self._lock:
            self._connections.add(connection)

    async def remove(self, connection: JsonConnection) -> None:
        async with self._lock:
            self._connections.discard(connection)

    async def broadcast(self, event: dict[str, Any]) -> None:
        async with self._broadcast_lock:
            version = (
                event.get("version")
                if event.get("type") == "config_published"
                else None
            )
            if isinstance(version, int) and version <= self._latest_config_version:
                return
            public_event = (
                {"type": "config_published", "version": version}
                if isinstance(version, int)
                else dict(event)
            )
            async with self._lock:
                connections = tuple(self._connections)
            if connections:
                results = await asyncio.gather(
                    *(
                        asyncio.wait_for(
                            connection.send_json(public_event),
                            timeout=self._send_timeout_seconds,
                        )
                        for connection in connections
                    ),
                    return_exceptions=True,
                )
                failed = [
                    connection
                    for connection, result in zip(connections, results, strict=True)
                    if isinstance(result, BaseException)
                ]
                if failed:
                    await asyncio.gather(
                        *(self._close(connection) for connection in failed),
                        return_exceptions=True,
                    )
                    async with self._lock:
                        for connection in failed:
                            self._connections.discard(connection)
            if isinstance(version, int):
                self._latest_config_version = version

    async def _close(self, connection: JsonConnection) -> None:
        try:
            await asyncio.wait_for(
                connection.close(), timeout=self._close_timeout_seconds
            )
        except asyncio.CancelledError:
            raise
        except Exception:
            return
