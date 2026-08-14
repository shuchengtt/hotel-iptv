import asyncio
import json
import logging
import re
from collections.abc import AsyncIterator, Callable, Mapping
from contextlib import asynccontextmanager
from dataclasses import dataclass, replace
from datetime import UTC, datetime, timedelta
from typing import Protocol
from urllib.parse import urlencode
from urllib.request import Request, urlopen


_MUNICIPALITIES = ("北京", "上海", "天津", "重庆")
_WEATHER_CONDITIONS = {
    0: "晴",
    1: "晴间多云",
    2: "多云",
    3: "阴",
    45: "雾",
    48: "雾凇",
    51: "毛毛雨",
    53: "毛毛雨",
    55: "毛毛雨",
    56: "冻毛毛雨",
    57: "冻毛毛雨",
    61: "小雨",
    63: "中雨",
    65: "大雨",
    66: "冻雨",
    67: "冻雨",
    71: "小雪",
    73: "中雪",
    75: "大雪",
    77: "雪粒",
    80: "阵雨",
    81: "强阵雨",
    82: "暴雨",
    85: "阵雪",
    86: "强阵雪",
    95: "雷阵雨",
    96: "雷暴伴冰雹",
    99: "雷暴伴冰雹",
}
_LOCATION_TTL = timedelta(hours=24)
_WEATHER_TTL = timedelta(minutes=20)
_FAILURE_COOLDOWN = timedelta(seconds=30)
_GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"
_FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
logger = logging.getLogger(__name__)


def city_search_term(address: str) -> str:
    normalized = address.strip()
    for municipality in _MUNICIPALITIES:
        if normalized.startswith(f"{municipality}市"):
            return municipality

    without_region = re.sub(
        r"^(?:.+?省|.+?自治区|.+?特别行政区)", "", normalized, count=1
    )
    match = re.match(r"(.+?)(?:市|自治州|地区|盟)", without_region)
    return match.group(1) if match else normalized


def weather_condition(code: int) -> str:
    return _WEATHER_CONDITIONS.get(code, "未知天气")


@dataclass(frozen=True)
class GeoLocation:
    city: str
    latitude: float
    longitude: float


@dataclass(frozen=True)
class WeatherSnapshot:
    city: str
    condition: str
    temperature_c: float
    observed_at: str
    stale: bool = False


class WeatherProvider(Protocol):
    async def geocode(self, query: str) -> GeoLocation | None: ...

    async def current(self, location: GeoLocation) -> WeatherSnapshot: ...


class OpenMeteoWeatherProvider:
    async def geocode(self, query: str) -> GeoLocation | None:
        payload = await asyncio.to_thread(
            self._get_json,
            f"{_GEOCODING_URL}?{urlencode({'name': query, 'count': 1, 'language': 'zh', 'countryCode': 'CN'})}",
        )
        if not isinstance(payload, Mapping):
            return None

        results = payload.get("results")
        if not isinstance(results, list) or not results:
            return None

        result = results[0]
        if not isinstance(result, Mapping):
            return None

        city = result.get("name")
        latitude = result.get("latitude")
        longitude = result.get("longitude")
        if not isinstance(city, str) or not city.strip():
            return None

        try:
            return GeoLocation(city.strip(), float(latitude), float(longitude))
        except (TypeError, ValueError):
            return None

    async def current(self, location: GeoLocation) -> WeatherSnapshot:
        payload = await asyncio.to_thread(
            self._get_json,
            f"{_FORECAST_URL}?{urlencode({'latitude': location.latitude, 'longitude': location.longitude, 'current': 'temperature_2m,weather_code', 'timezone': 'auto'})}",
        )
        if not isinstance(payload, Mapping):
            raise ValueError("Open-Meteo response must be an object")

        current = payload.get("current")
        if not isinstance(current, Mapping):
            raise ValueError("Open-Meteo current weather is missing")

        observed_at = current.get("time")
        if not isinstance(observed_at, str) or not observed_at:
            raise ValueError("Open-Meteo observation time is missing")

        try:
            temperature_c = float(current["temperature_2m"])
            code = int(current["weather_code"])
        except (KeyError, TypeError, ValueError) as exc:
            raise ValueError("Open-Meteo current weather is invalid") from exc

        return WeatherSnapshot(
            city=location.city,
            condition=weather_condition(code),
            temperature_c=temperature_c,
            observed_at=observed_at,
        )

    @staticmethod
    def _get_json(url: str) -> object:
        request = Request(url, method="GET")
        with urlopen(request, timeout=5) as response:
            return json.loads(response.read().decode("utf-8"))


@dataclass(frozen=True)
class _CachedLocation:
    location: GeoLocation
    fetched_at: datetime


@dataclass(frozen=True)
class _CachedWeather:
    snapshot: WeatherSnapshot
    fetched_at: datetime


@dataclass
class _QueryLock:
    lock: asyncio.Lock
    users: int = 0


class WeatherService:
    def __init__(
        self,
        provider: WeatherProvider | None = None,
        now: Callable[[], datetime] | None = None,
    ) -> None:
        self._provider = provider or OpenMeteoWeatherProvider()
        self._now = now or (lambda: datetime.now(UTC))
        self._locations: dict[str, _CachedLocation] = {}
        self._weather: dict[str, _CachedWeather] = {}
        self._failure_until: dict[str, datetime] = {}
        self._query_locks: dict[str, _QueryLock] = {}

    async def current(self, address: str) -> WeatherSnapshot | None:
        query = city_search_term(address)
        if not query:
            return None

        now = self._now()
        cached_snapshot = self._fresh_snapshot(query, now)
        if cached_snapshot is not None:
            return cached_snapshot
        if self._failure_in_cooldown(query, now):
            return self._stale_snapshot(query)

        async with self._single_flight(query):
            now = self._now()
            cached_snapshot = self._fresh_snapshot(query, now)
            if cached_snapshot is not None:
                return cached_snapshot
            if self._failure_in_cooldown(query, now):
                return self._stale_snapshot(query)

            return await self._refresh(query, now)

    async def _refresh(self, query: str, now: datetime) -> WeatherSnapshot | None:
        cached_location = self._locations.get(query)
        if (
            cached_location is not None
            and now - cached_location.fetched_at < _LOCATION_TTL
        ):
            location = cached_location.location
        else:
            try:
                location = await self._provider.geocode(query)
            except (OSError, ValueError):
                logger.warning("Weather geocoding failed", exc_info=True)
                self._mark_failure(query)
                return self._stale_snapshot(query)
            if location is None:
                self._mark_failure(query)
                return self._stale_snapshot(query)
            now = self._now()
            self._locations[query] = _CachedLocation(
                location=location, fetched_at=now
            )

        cached = self._weather.get(query)
        if cached is not None and now - cached.fetched_at < _WEATHER_TTL:
            return cached.snapshot

        try:
            snapshot = await self._provider.current(location)
        except (OSError, ValueError):
            logger.warning("Weather lookup failed", exc_info=True)
            self._mark_failure(query)
            return self._stale_snapshot(query)

        self._weather[query] = _CachedWeather(
            snapshot=snapshot, fetched_at=self._now()
        )
        self._failure_until.pop(query, None)
        return snapshot

    def _fresh_snapshot(
        self, query: str, now: datetime
    ) -> WeatherSnapshot | None:
        cached_location = self._locations.get(query)
        cached_weather = self._weather.get(query)
        if (
            cached_location is not None
            and now - cached_location.fetched_at < _LOCATION_TTL
            and cached_weather is not None
            and now - cached_weather.fetched_at < _WEATHER_TTL
        ):
            return cached_weather.snapshot
        return None

    def _stale_snapshot(self, query: str) -> WeatherSnapshot | None:
        cached = self._weather.get(query)
        return replace(cached.snapshot, stale=True) if cached else None

    def _failure_in_cooldown(self, query: str, now: datetime) -> bool:
        retry_at = self._failure_until.get(query)
        if retry_at is None:
            return False
        if now < retry_at:
            return True
        self._failure_until.pop(query, None)
        return False

    def _mark_failure(self, query: str) -> None:
        now = self._now()
        self._failure_until = {
            key: retry_at
            for key, retry_at in self._failure_until.items()
            if retry_at > now
        }
        self._failure_until[query] = now + _FAILURE_COOLDOWN

    @asynccontextmanager
    async def _single_flight(self, query: str) -> AsyncIterator[None]:
        entry = self._query_locks.get(query)
        if entry is None:
            entry = _QueryLock(asyncio.Lock())
            self._query_locks[query] = entry
        entry.users += 1
        try:
            async with entry.lock:
                yield
        finally:
            entry.users -= 1
            if entry.users == 0 and self._query_locks.get(query) is entry:
                self._query_locks.pop(query, None)
