from io import BytesIO
from pathlib import Path
from uuid import uuid4

from fastapi import HTTPException, UploadFile, status
from PIL import Image, UnidentifiedImageError


MAX_ASSET_BYTES = 8 * 1024 * 1024
MAX_IMAGE_DIMENSION = 4096
ALLOWED_CONTENT_TYPES = {
    "image/jpeg": ("JPEG", ".jpg"),
    "image/png": ("PNG", ".png"),
    "image/webp": ("WEBP", ".webp"),
}


async def validate_and_store_image(file: UploadFile, assets_dir: Path) -> tuple[str, str, int]:
    expected = ALLOWED_CONTENT_TYPES.get(file.content_type or "")
    if expected is None:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="仅支持 JPEG、PNG 和 WebP 图片",
        )

    content = await file.read(MAX_ASSET_BYTES + 1)
    if len(content) > MAX_ASSET_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
            detail="图片不能超过 8 MiB",
        )

    expected_format, extension = expected
    try:
        with Image.open(BytesIO(content)) as image:
            actual_format = image.format
            width, height = image.size
            image.verify()
    except (Image.DecompressionBombError, UnidentifiedImageError, OSError, SyntaxError):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="图片内容无效",
        ) from None

    if actual_format != expected_format:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="图片内容与媒体类型不匹配",
        )
    if width > MAX_IMAGE_DIMENSION or height > MAX_IMAGE_DIMENSION:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="图片尺寸不能超过 4096x4096",
        )
    assets_dir.mkdir(parents=True, exist_ok=True)
    storage_key = f"{uuid4().hex}{extension}"
    destination = safe_asset_path(assets_dir, storage_key)
    with destination.open("xb") as output:
        output.write(content)
    return storage_key, file.content_type or "", len(content)


def safe_asset_path(assets_dir: Path, storage_key: str) -> Path:
    if not storage_key or Path(storage_key).name != storage_key:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    root = assets_dir.resolve()
    candidate = (root / storage_key).resolve()
    if candidate.parent != root:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    return candidate


def delete_stored_asset(assets_dir: Path, storage_key: str) -> None:
    path = safe_asset_path(assets_dir, storage_key)
    path.unlink(missing_ok=True)
