import asyncio
from collections.abc import Mapping
from typing import Any, Protocol


class JsonConnection(Protocol):
    async def send_json(self, payload: Mapping[str, Any]) -> None: ...


class WsHub:
    def __init__(self, *, send_timeout_seconds: float = 5.0) -> None:
        self._connections: set[JsonConnection] = set()
        self._lock = asyncio.Lock()
        self._broadcast_lock = asyncio.Lock()
        self._send_timeout_seconds = send_timeout_seconds
        self._latest_config_version = 0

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
            async with self._lock:
                connections = tuple(self._connections)
            if connections:
                results = await asyncio.gather(
                    *(
                        asyncio.wait_for(
                            connection.send_json(event),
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
                    async with self._lock:
                        for connection in failed:
                            self._connections.discard(connection)
            if isinstance(version, int):
                self._latest_config_version = version
