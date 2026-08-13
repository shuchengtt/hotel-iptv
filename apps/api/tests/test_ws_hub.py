import asyncio

import pytest

from iptv_api.services.ws_hub import WsHub


class RecordingConnection:
    def __init__(self) -> None:
        self.events: list[dict] = []

    async def send_json(self, payload) -> None:
        self.events.append(dict(payload))


@pytest.mark.asyncio
async def test_broadcast_times_out_and_removes_stalled_connection() -> None:
    class StalledConnection:
        async def send_json(self, payload) -> None:
            await asyncio.Event().wait()

    stalled = StalledConnection()
    healthy = RecordingConnection()
    hub = WsHub(send_timeout_seconds=0.01)
    await hub.add(stalled)
    await hub.add(healthy)

    await asyncio.wait_for(
        hub.broadcast({"type": "config_published", "version": 1}), timeout=0.2
    )
    await hub.broadcast({"type": "config_published", "version": 2})

    assert healthy.events == [
        {"type": "config_published", "version": 1},
        {"type": "config_published", "version": 2},
    ]


@pytest.mark.asyncio
async def test_config_published_deduplicates_stale_versions() -> None:
    connection = RecordingConnection()
    hub = WsHub()
    await hub.add(connection)

    await hub.broadcast({"type": "config_published", "version": 3})
    await hub.broadcast({"type": "config_published", "version": 3})
    await hub.broadcast({"type": "config_published", "version": 2})
    await hub.broadcast({"type": "config_published", "version": 4})

    assert [event["version"] for event in connection.events] == [3, 4]


@pytest.mark.asyncio
async def test_broadcasts_are_serialized() -> None:
    entered = asyncio.Event()
    release = asyncio.Event()

    class BlockingConnection(RecordingConnection):
        async def send_json(self, payload) -> None:
            if payload["version"] == 1:
                entered.set()
                await release.wait()
            await super().send_json(payload)

    connection = BlockingConnection()
    hub = WsHub(send_timeout_seconds=1)
    await hub.add(connection)
    first = asyncio.create_task(
        hub.broadcast({"type": "config_published", "version": 1})
    )
    await entered.wait()
    second = asyncio.create_task(
        hub.broadcast({"type": "config_published", "version": 2})
    )
    await asyncio.sleep(0)

    assert connection.events == []
    release.set()
    await asyncio.gather(first, second)
    assert [event["version"] for event in connection.events] == [1, 2]
