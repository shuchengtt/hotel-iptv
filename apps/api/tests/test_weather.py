import asyncio
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
import json

import pytest

import iptv_api.services.weather as weather
from iptv_api.services.weather import (
    GeoLocation,
    OpenMeteoWeatherProvider,
    WeatherService,
    WeatherSnapshot,
    city_search_term,
    weather_condition,
)


@dataclass
class MutableClock:
    value: datetime

    def now(self) -> datetime:
        return self.value

    def advance(self, duration: timedelta) -> None:
        self.value += duration


@dataclass
class FakeWeatherProvider:
    location: GeoLocation | None = GeoLocation("南阳", 32.9908, 112.5283)
    geocode_failure: Exception | None = None
    failure: Exception | None = None
    geocode_calls: int = 0
    current_calls: int = 0

    async def geocode(self, query: str) -> GeoLocation | None:
        self.geocode_calls += 1
        if self.geocode_failure:
            raise self.geocode_failure
        return self.location

    async def current(self, location: GeoLocation) -> WeatherSnapshot:
        self.current_calls += 1
        if self.failure:
            raise self.failure
        return WeatherSnapshot(
            city=location.city,
            condition="晴",
            temperature_c=26.5,
            observed_at="2026-08-14T00:00:00+00:00",
        )


@dataclass
class BlockingWeatherProvider:
    geocode_calls: int = 0
    current_calls: int = 0
    geocode_started: asyncio.Event = field(default_factory=asyncio.Event)
    release_geocode: asyncio.Event = field(default_factory=asyncio.Event)

    async def geocode(self, query: str) -> GeoLocation:
        self.geocode_calls += 1
        self.geocode_started.set()
        await self.release_geocode.wait()
        return GeoLocation("南阳", 32.9908, 112.5283)

    async def current(self, location: GeoLocation) -> WeatherSnapshot:
        self.current_calls += 1
        return WeatherSnapshot(
            city=location.city,
            condition="晴",
            temperature_c=26.5,
            observed_at="2026-08-14T00:00:00+00:00",
        )


@dataclass
class CancellationResistantBlockingWeatherProvider:
    geocode_calls: int = 0
    current_calls: int = 0
    geocode_started: asyncio.Event = field(default_factory=asyncio.Event)
    release_geocode: asyncio.Event = field(default_factory=asyncio.Event)

    async def geocode(self, query: str) -> GeoLocation:
        self.geocode_calls += 1
        self.geocode_started.set()
        await asyncio.shield(self.release_geocode.wait())
        return GeoLocation("南阳", 32.9908, 112.5283)

    async def current(self, location: GeoLocation) -> WeatherSnapshot:
        self.current_calls += 1
        return WeatherSnapshot(
            city=location.city,
            condition="晴",
            temperature_c=26.5,
            observed_at="2026-08-14T00:00:00+00:00",
        )


@dataclass
class DelayedWeatherProvider:
    clock: MutableClock
    geocode_delay: timedelta = timedelta(hours=1)
    current_delay: timedelta = timedelta(hours=1)
    geocode_calls: int = 0
    current_calls: int = 0

    async def geocode(self, query: str) -> GeoLocation:
        self.geocode_calls += 1
        self.clock.advance(self.geocode_delay)
        return GeoLocation("南阳", 32.9908, 112.5283)

    async def current(self, location: GeoLocation) -> WeatherSnapshot:
        self.current_calls += 1
        self.clock.advance(self.current_delay)
        return WeatherSnapshot(
            city=location.city,
            condition="晴",
            temperature_c=26.5,
            observed_at="2026-08-14T00:00:00+00:00",
        )


class FakeUrlOpenResponse:
    def __init__(self, payload: object) -> None:
        self._body = json.dumps(payload).encode("utf-8")

    def __enter__(self) -> "FakeUrlOpenResponse":
        return self

    def __exit__(self, exc_type: object, exc_value: object, traceback: object) -> None:
        return None

    def read(self) -> bytes:
        return self._body


@pytest.mark.parametrize(
    ("address", "expected"),
    [
        ("河南省南阳市卧龙区中州路", "南阳"),
        ("广西壮族自治区南宁市青秀区", "南宁"),
        ("北京市朝阳区建国路", "北京"),
        ("演示酒店一层", "演示酒店一层"),
    ],
)
def test_city_search_term_extracts_searchable_city(address: str, expected: str) -> None:
    assert city_search_term(address) == expected


@pytest.mark.parametrize(
    ("code", "expected"),
    [(0, "晴"), (2, "多云"), (61, "小雨"), (95, "雷阵雨"), (999, "未知天气")],
)
def test_weather_condition_uses_simplified_chinese(code: int, expected: str) -> None:
    assert weather_condition(code) == expected


async def test_service_reuses_location_and_weather_inside_ttl() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)

    first = await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=19))
    second = await service.current("河南省南阳市")

    assert second == first
    assert provider.geocode_calls == 1
    assert provider.current_calls == 1


async def test_service_reuses_location_before_24_hours_and_regeocodes_at_expiry() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)

    await service.current("河南省南阳市")
    clock.advance(timedelta(hours=23, minutes=59))
    await service.current("河南省南阳市")
    assert provider.geocode_calls == 1

    clock.advance(timedelta(minutes=1))
    await service.current("河南省南阳市")

    assert provider.geocode_calls == 2


async def test_service_measures_cache_ttls_after_successful_provider_calls() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = DelayedWeatherProvider(clock)
    service = WeatherService(provider, now=clock.now)

    await service.current("河南省南阳市")
    provider.geocode_delay = timedelta()
    provider.current_delay = timedelta()

    clock.advance(timedelta(minutes=19))
    await service.current("河南省南阳市")
    assert provider.current_calls == 1

    clock.advance(timedelta(hours=22, minutes=40))
    await service.current("河南省南阳市")
    assert provider.geocode_calls == 1

    clock.advance(timedelta(minutes=1))
    await service.current("河南省南阳市")
    assert provider.geocode_calls == 2


async def test_service_refreshes_weather_at_ttl_without_regeocoding() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)

    await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=20))
    await service.current("河南省南阳市")

    assert provider.geocode_calls == 1
    assert provider.current_calls == 2


async def test_service_single_flights_concurrent_requests_for_same_address() -> None:
    provider = BlockingWeatherProvider()
    service = WeatherService(provider)
    requests = [
        asyncio.create_task(service.current("河南省南阳市卧龙区"))
        for _ in range(12)
    ]
    await provider.geocode_started.wait()
    for _ in range(12):
        await asyncio.sleep(0)
    provider.release_geocode.set()

    results = await asyncio.gather(*requests)

    expected = WeatherSnapshot(
        city="南阳",
        condition="晴",
        temperature_c=26.5,
        observed_at="2026-08-14T00:00:00+00:00",
    )
    assert results == [expected] * 12
    assert provider.geocode_calls == 1
    assert provider.current_calls == 1
    assert service._refresh_tasks == {}


async def test_service_single_flight_survives_holder_cancellation() -> None:
    provider = CancellationResistantBlockingWeatherProvider()
    service = WeatherService(provider)

    holder = asyncio.create_task(service.current("河南省南阳市卧龙区"))
    await provider.geocode_started.wait()
    waiter = asyncio.create_task(service.current("河南省南阳市卧龙区"))
    await asyncio.sleep(0)

    holder.cancel()
    with pytest.raises(asyncio.CancelledError):
        await holder
    for _ in range(5):
        await asyncio.sleep(0)

    calls_before_release = provider.geocode_calls
    assert len(service._refresh_tasks) == 1
    assert not next(iter(service._refresh_tasks.values())).done()
    provider.release_geocode.set()
    result = await waiter

    assert result == WeatherSnapshot(
        city="南阳",
        condition="晴",
        temperature_c=26.5,
        observed_at="2026-08-14T00:00:00+00:00",
    )
    assert calls_before_release == 1
    assert provider.geocode_calls == 1
    assert provider.current_calls == 1
    assert service._refresh_tasks == {}


async def test_service_single_flights_failure_burst_during_cooldown() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    assert await service.current("河南省南阳市") is not None
    clock.advance(timedelta(minutes=21))
    provider.failure = OSError("offline")

    results = await asyncio.gather(
        *(service.current("河南省南阳市") for _ in range(12))
    )

    assert all(result is not None and result.stale for result in results)
    assert provider.current_calls == 2
    assert (await service.current("河南省南阳市")).stale is True
    assert provider.current_calls == 2

    clock.advance(timedelta(minutes=1))
    assert (await service.current("河南省南阳市")).stale is True
    assert provider.current_calls == 3


async def test_service_returns_stale_snapshot_when_provider_fails() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)

    original = await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=21))
    provider.failure = OSError("offline")
    snapshot = await service.current("河南省南阳市")

    assert original is not None
    assert snapshot is not None
    assert snapshot.stale is True
    assert snapshot.city == original.city
    assert provider.current_calls == 2


async def test_service_returns_stale_snapshot_when_expired_geocode_raises() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    assert await service.current("河南省南阳市") is not None
    clock.advance(timedelta(hours=24, minutes=1))
    provider.geocode_failure = OSError("offline")

    snapshot = await service.current("河南省南阳市")

    assert snapshot == WeatherSnapshot(
        city="南阳",
        condition="晴",
        temperature_c=26.5,
        observed_at="2026-08-14T00:00:00+00:00",
        stale=True,
    )
    assert provider.geocode_calls == 2
    assert provider.current_calls == 1


async def test_service_returns_stale_snapshot_when_expired_geocode_has_no_result() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    assert await service.current("河南省南阳市") is not None
    clock.advance(timedelta(hours=24, minutes=1))
    provider.location = None

    snapshot = await service.current("河南省南阳市")

    assert snapshot == WeatherSnapshot(
        city="南阳",
        condition="晴",
        temperature_c=26.5,
        observed_at="2026-08-14T00:00:00+00:00",
        stale=True,
    )
    assert provider.geocode_calls == 2
    assert provider.current_calls == 1


async def test_service_returns_none_for_blank_or_unresolvable_address() -> None:
    provider = FakeWeatherProvider(location=None)
    service = WeatherService(provider)

    assert await service.current("") is None
    assert await service.current("未知地址") is None
    assert provider.geocode_calls == 1


async def test_open_meteo_provider_uses_required_urls_and_timeout(monkeypatch) -> None:
    responses = iter(
        [
            {
                "results": [
                    {"name": "南阳", "latitude": 32.9908, "longitude": 112.5283}
                ]
            },
            {
                "current": {
                    "temperature_2m": 26.5,
                    "weather_code": 2,
                    "time": "2026-08-14T08:00",
                }
            },
        ]
    )
    requests: list[tuple[str, int]] = []

    def fake_urlopen(request: object, timeout: int) -> FakeUrlOpenResponse:
        requests.append((request.full_url, timeout))
        return FakeUrlOpenResponse(next(responses))

    monkeypatch.setattr(weather, "urlopen", fake_urlopen)
    provider = OpenMeteoWeatherProvider()

    location = await provider.geocode("南阳")
    assert location == GeoLocation("南阳", 32.9908, 112.5283)
    assert await provider.current(location) == WeatherSnapshot(
        city="南阳",
        condition="多云",
        temperature_c=26.5,
        observed_at="2026-08-14T08:00",
    )
    assert requests == [
        (
            "https://geocoding-api.open-meteo.com/v1/search?name=%E5%8D%97%E9%98%B3&count=1&language=zh&countryCode=CN",
            5,
        ),
        (
            "https://api.open-meteo.com/v1/forecast?latitude=32.9908&longitude=112.5283&current=temperature_2m%2Cweather_code&timezone=auto",
            5,
        ),
    ]
