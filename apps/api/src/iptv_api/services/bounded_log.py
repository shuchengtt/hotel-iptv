import re
from collections import deque


_CREDENTIALS = re.compile(
    r"(?i)\b((?:https?|rtsp|rtmp)://)[^/@\s]+@"
)
_AUTHORIZATION = re.compile(r"(?i)(authorization\s*:\s*)[^\r\n]+")
_QUERY_SECRET = re.compile(
    r"(?i)([?&](?:access_token|api_key|apikey|auth|authorization|key|password|"
    r"passwd|secret|sig|signature|token)=)[^&\s]+"
)


class BoundedLineBuffer:
    def __init__(self, max_bytes: int = 16_384, max_lines: int = 100) -> None:
        if max_bytes <= 0 or max_lines <= 0:
            raise ValueError("日志容量必须大于零")
        self._max_bytes = max_bytes
        self._max_lines = max_lines
        self._lines: deque[str] = deque()

    def append(self, value: str) -> None:
        for line in value.splitlines():
            safe_line = _redact(line)
            if len(safe_line.encode("utf-8")) > self._max_bytes:
                continue
            self._lines.append(safe_line)
            self._trim()

    def text(self) -> str:
        return "\n".join(self._lines)

    def _trim(self) -> None:
        while len(self._lines) > self._max_lines:
            self._lines.popleft()
        while self._lines and len(self.text().encode("utf-8")) > self._max_bytes:
            self._lines.popleft()


def _redact(line: str) -> str:
    value = _CREDENTIALS.sub(r"\1********@", line)
    value = _AUTHORIZATION.sub(r"\1********", value)
    return _QUERY_SECRET.sub(r"\1********", value)
