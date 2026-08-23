import json
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Any, Protocol
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import Request, urlopen

from iptv_api.config import Settings


class MediaMtxError(RuntimeError):
    message = "MediaMTX 服务异常"


class MediaMtxConnectionError(MediaMtxError):
    message = "MediaMTX 连接失败"


class MediaMtxResponseError(MediaMtxError):
    message = "MediaMTX 响应异常"


class MediaMtxSchemaError(MediaMtxError):
    message = "MediaMTX 响应格式无效"


@dataclass(frozen=True)
class HttpResponse:
    status_code: int
    body: bytes

    def json(self) -> object:
        return json.loads(self.body.decode("utf-8"))


class HttpTransport(Protocol):
    def get(self, url: str) -> HttpResponse: ...


class HttpRequestTransport(Protocol):
    def request(
        self, method: str, url: str, body: bytes | None = None
    ) -> HttpResponse: ...


class UrlLibTransport:
    def get(self, url: str) -> HttpResponse:
        return self.request("GET", url)

    def request(
        self, method: str, url: str, body: bytes | None = None
    ) -> HttpResponse:
        if method not in {"GET", "POST", "DELETE"}:
            raise MediaMtxResponseError()
        headers = {"Content-Type": "application/json"} if body is not None else {}
        request = Request(url, data=body, headers=headers, method=method)
        try:
            with urlopen(request, timeout=5) as response:
                return HttpResponse(response.status, response.read())
        except HTTPError as exc:
            return HttpResponse(exc.code, exc.read())
        except (URLError, OSError) as exc:
            raise MediaMtxConnectionError() from exc


class MediaMtxClient:
    def __init__(
        self,
        base_url: str | None = None,
        transport: HttpTransport | None = None,
    ) -> None:
        configured_url = base_url or Settings().mediamtx_api_url
        self._base_url = configured_url.rstrip("/")
        if not self._base_url.endswith("/v3"):
            self._base_url += "/v3"
        self._transport = transport or UrlLibTransport()

    def path_ready(self, path: str) -> bool:
        response = self._get(f"/paths/get/{self._path_name(path)}")
        if response.status_code == 404:
            return False
        payload = self._payload(response)
        ready = payload.get("ready")
        if not isinstance(ready, bool):
            raise MediaMtxSchemaError()
        return ready

    def list_paths(self) -> list[dict[str, Any]]:
        return self._items("/paths/list")

    def list_sessions(self) -> list[dict[str, Any]]:
        return self._items("/rtspsessions/list")

    def _items(self, path: str) -> list[dict[str, Any]]:
        result: list[dict[str, Any]] = []
        page = 0
        while True:
            suffix = path if page == 0 else f"{path}?page={page}"
            payload = self._payload(self._get(suffix))
            items = payload.get("items")
            page_count = payload.get("pageCount", 1)
            if (
                not isinstance(items, list)
                or not all(isinstance(item, dict) for item in items)
                or not isinstance(page_count, int)
                or page_count < 0
            ):
                raise MediaMtxSchemaError()
            result.extend(items)
            if page_count == 0:
                return result
            page += 1
            if page >= page_count:
                return result

    def _get(self, path: str) -> HttpResponse:
        try:
            response = self._transport.get(f"{self._base_url}{path}")
        except MediaMtxError:
            raise
        except Exception as exc:
            raise MediaMtxConnectionError() from exc
        if not isinstance(response.status_code, int):
            raise MediaMtxSchemaError()
        if response.status_code not in {200, 404}:
            raise MediaMtxResponseError()
        return response

    @staticmethod
    def _payload(response: HttpResponse) -> Mapping[str, Any]:
        if response.status_code != 200:
            raise MediaMtxResponseError()
        try:
            payload = response.json()
        except Exception as exc:
            raise MediaMtxSchemaError() from exc
        if not isinstance(payload, dict):
            raise MediaMtxSchemaError()
        return payload

    @staticmethod
    def _path_name(path: str) -> str:
        name = path.strip().lstrip("/")
        if not name:
            raise MediaMtxSchemaError()
        return quote(name, safe="/")
