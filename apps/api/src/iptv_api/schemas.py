from typing import Any
from uuid import UUID

from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.orm import Session

from iptv_api.models import (
    DraftAnnouncement,
    DraftChannel,
    DraftHotel,
    VodEpisode,
    VodTitle,
)
from iptv_api.security import encrypt_source_secret


class PublishedSnapshot(BaseModel):
    public_payload: dict[str, Any]
    private_source_payload: dict[str, Any]


def build_published_snapshot(session: Session) -> PublishedSnapshot:
    hotel = session.scalar(select(DraftHotel).order_by(DraftHotel.created_at).limit(1))
    channels = session.scalars(
        select(DraftChannel)
        .where(DraftChannel.enabled.is_(True))
        .order_by(DraftChannel.sort_order, DraftChannel.number)
    ).all()
    announcements = session.scalars(
        select(DraftAnnouncement)
        .where(DraftAnnouncement.enabled.is_(True))
        .order_by(DraftAnnouncement.sort_order, DraftAnnouncement.starts_at)
    ).all()
    vod_titles = session.scalars(
        select(VodTitle)
        .where(VodTitle.enabled.is_(True))
        .order_by(VodTitle.sort_order, VodTitle.created_at, VodTitle.id)
    ).all()
    vod_episodes = session.scalars(
        select(VodEpisode)
        .where(
            VodEpisode.enabled.is_(True),
            VodEpisode.title_id.in_([title.id for title in vod_titles]),
        )
        .order_by(
            VodEpisode.sort_order,
            VodEpisode.episode_number,
            VodEpisode.created_at,
            VodEpisode.id,
        )
    ).all() if vod_titles else []
    episodes_by_title: dict[UUID, list[VodEpisode]] = {
        title.id: [] for title in vod_titles
    }
    for episode in vod_episodes:
        episodes_by_title[episode.title_id].append(episode)

    public_payload = {
        "hotel": None
        if hotel is None
        else {
            "name": hotel.name,
            "logo_asset_id": _uuid_text(hotel.logo_asset_id),
            "welcome_message": hotel.welcome_message,
            "description": hotel.description,
            "phone": hotel.phone,
            "address": hotel.address,
            "gallery_asset_ids": hotel.gallery_asset_ids,
        },
        "channels": [
            {
                "id": str(channel.id),
                "number": channel.number,
                "name": channel.name,
                "slug": channel.slug,
                "logo_asset_id": _uuid_text(channel.logo_asset_id),
                "sort_order": channel.sort_order,
                "media_path": channel.media_path,
                "category": channel.category,
                "subcategory": channel.subcategory,
                "quality": channel.quality,
            }
            for channel in channels
        ],
        "announcements": [
            {
                "id": str(announcement.id),
                "title": announcement.title,
                "summary": announcement.summary,
                "content": announcement.content,
                "starts_at": announcement.starts_at.isoformat(),
                "ends_at": announcement.ends_at.isoformat(),
                "sort_order": announcement.sort_order,
            }
            for announcement in announcements
        ],
        "vod": [
            {
                "id": str(title.id),
                "title": title.title,
                "category": title.category,
                "cover_asset_id": _uuid_text(title.cover_asset_id),
                "introduction": title.introduction,
                "sort_order": title.sort_order,
                "episodes": [
                    {
                        "id": str(episode.id),
                        "episode_number": episode.episode_number,
                        "name": episode.name,
                        "storage_key": episode.storage_key,
                        "duration_ms": episode.duration_ms,
                        "width": episode.width,
                        "height": episode.height,
                        "video_codec": episode.video_codec,
                        "audio_codec": episode.audio_codec,
                        "sort_order": episode.sort_order,
                    }
                    for episode in episodes_by_title[title.id]
                ],
            }
            for title in vod_titles
        ],
    }
    private_source_payload = {
        "channels": [
            {
                "id": str(channel.id),
                "slug": channel.slug,
                "source_type": channel.source_type,
                "source_url_encrypted": encrypt_source_secret(channel.source_url),
                "source_username": channel.source_username,
                "source_password_encrypted": channel.source_password_encrypted,
                "source_headers_encrypted": channel.source_headers_encrypted,
                "source_mode": channel.source_mode,
                "multicast_address": channel.multicast_address,
                "multicast_port": channel.multicast_port,
            }
            for channel in channels
        ]
    }
    return PublishedSnapshot(
        public_payload=public_payload,
        private_source_payload=private_source_payload,
    )


def _uuid_text(value: UUID | None) -> str | None:
    return None if value is None else str(value)
