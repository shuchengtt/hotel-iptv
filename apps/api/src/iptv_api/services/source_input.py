from typing import Literal


SourceType = Literal["hls", "http_stream", "rtsp", "udp_multicast"]


def multicast_source_url(address: str, port: int) -> str:
    query = "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
    return f"udp://@{address}:{port}?{query}"
