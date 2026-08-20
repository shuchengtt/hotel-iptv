import ipaddress
from collections.abc import Mapping
from typing import Literal, cast


SourceType = Literal["hls", "http_stream", "rtsp", "udp_multicast"]
SourceMode = Literal["unicast", "multicast"]


def multicast_source_url(address: str, port: int) -> str:
    query = "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
    return f"udp://@{address}:{port}?{query}"


def published_source_mode(payload: Mapping[str, object]) -> SourceMode:
    mode = payload.get("source_mode", "unicast")
    if mode not in {"unicast", "multicast"}:
        raise ValueError("已发布直播源模式无效")
    return cast(SourceMode, mode)


def published_multicast_source_url(payload: Mapping[str, object]) -> str:
    address = payload.get("multicast_address")
    port = payload.get("multicast_port")
    if not isinstance(address, str):
        raise ValueError("已发布组播地址无效")
    try:
        parsed = ipaddress.IPv4Address(address)
    except ipaddress.AddressValueError as exc:
        raise ValueError("已发布组播地址无效") from exc
    if not parsed.is_multicast:
        raise ValueError("已发布组播地址无效")
    if isinstance(port, bool) or not isinstance(port, int) or not 1 <= port <= 65535:
        raise ValueError("已发布组播端口无效")
    return multicast_source_url(address, port)
