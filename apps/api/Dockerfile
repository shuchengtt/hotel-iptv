FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

# Install ffmpeg/ffprobe from Debian apt instead of pulling mwader/static-ffmpeg.
# Both Debian trixie's ffmpeg package and python:3.12-slim are cached locally so
# this build is network-independent. Functionally equivalent (libx264 + aac are
# in the stock ffmpeg package).
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*

COPY pyproject.toml ./
COPY src ./src
COPY alembic.ini ./
COPY alembic ./alembic
COPY tests ./tests

RUN pip install --no-cache-dir --timeout 120 --retries 5 \
    -i https://mirrors.aliyun.com/pypi/simple/ \
    --trusted-host mirrors.aliyun.com \
    ".[test]"

CMD ["uvicorn", "iptv_api.main:app", "--host", "0.0.0.0", "--port", "8000"]
