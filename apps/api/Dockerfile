FROM mwader/static-ffmpeg:8.1.2 AS ffmpeg

FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

COPY --from=ffmpeg /ffmpeg /usr/local/bin/ffmpeg
COPY --from=ffmpeg /ffprobe /usr/local/bin/ffprobe

COPY pyproject.toml ./
COPY src ./src
COPY alembic.ini ./
COPY alembic ./alembic
COPY tests ./tests

RUN pip install --no-cache-dir --timeout 120 --retries 5 ".[test]"

CMD ["uvicorn", "iptv_api.main:app", "--host", "0.0.0.0", "--port", "8000"]
