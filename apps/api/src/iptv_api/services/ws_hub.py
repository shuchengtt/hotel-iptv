import asyncio
from collections.abc import Mapping
from typing import Any, Protocol


class JsonConnection(Protocol):
    async def send_json(self, payload: Mapping[str, Any]) -> None: ...


class WsHub:
    def __init__(self) -> None:
        self._connections: set[JsonConnection] = set()
        self._lock = asyncio.Lock()

    async def add(self, connection: JsonConnection) -> None:
        async with self._lock:
            self._connections.add(connection)

    async def remove(self, connection: JsonConnection) -> None:
        async with self._lock:
            self._connections.discard(connection)

    async def broadcast(self, event: dict[str, Any]) -> None:
        async with self._lock:
            connections = tuple(self._connections)
        if not connections:
            return
        results = await asyncio.gather(
            *(connection.send_json(event) for connection in connections),
            return_exceptions=True,
        )
        failed = [
            connection
            for connection, result in zip(connections, results, strict=True)
            if isinstance(result, Exception)
        ]
        if failed:
            async with self._lock:
                for connection in failed:
                    self._connections.discard(connection)
