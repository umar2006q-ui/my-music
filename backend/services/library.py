from datetime import timedelta
from pathlib import Path

from sqlalchemy import and_, delete, func, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from backend.database.db import Database, next_revision
from backend.database.models import Channel, Device, DeviceFile, ErrorLog, Music, utcnow

READY = Music.processing_status == "ready"
EDITABLE = ("title", "artist", "album")


def matching(query: str = "", artist: str | None = None, album: str | None = None, format: str | None = None):
    stmt = select(Music).where(READY)
    for word in query.casefold().split():
        stmt = stmt.where(Music.search_text.contains(word, autoescape=True))
    if artist is not None:
        stmt = stmt.where(Music.artist == artist)
    if album is not None:
        stmt = stmt.where(Music.album == album)
    if format is not None:
        stmt = stmt.where(Music.format == format)
    return stmt


async def page(db: Database, stmt, limit: int, offset: int) -> tuple[list[Music], int]:
    async with db.read() as s:
        total = await s.scalar(select(func.count()).select_from(stmt.subquery()))
        rows = await s.scalars(stmt.order_by(Music.published_at.desc(), Music.id.desc()).limit(limit).offset(offset))
        return list(rows), total


async def get_ready(db: Database, music_id: int) -> Music | None:
    async with db.read() as s:
        return await s.scalar(select(Music).where(Music.id == music_id, READY))


async def edit(db: Database, music_id: int, values: dict[str, str]) -> Music | None:
    async with db.tx() as s:
        music = await s.scalar(select(Music).where(Music.id == music_id, READY))
        if music:
            for key in EDITABLE:
                if key in values:
                    setattr(music, key, values[key])
            music.metadata_edited = True
            music.refresh_search()
            music.revision = await next_revision(s)
        return music


async def remove(db: Database, files_dir: Path, music_id: int) -> bool:
    """Leaves a tombstone, so a rescan does not bring the track back. Copies on phones are untouched."""
    async with db.tx() as s:
        music = await s.scalar(select(Music).where(Music.id == music_id, READY))
        if music is None:
            return False
        path, music.path = music.path, None
        music.processing_status = "deleted"
        if music.download_status != "downloading":
            music.download_status = "none"
        music.revision = await next_revision(s)
    if path:
        (files_dir / path).unlink(missing_ok=True)
    return True


async def request_file(db: Database, music_id: int) -> None:
    """Queues a staged file that retention removed to be fetched from Telegram again."""
    async with db.tx() as s:
        await s.execute(
            update(Music)
            .where(Music.id == music_id, READY, Music.download_status.in_(["evicted", "failed"]))
            .values(download_status="pending", attempts=0, next_attempt_at=utcnow()))


async def retry_failed(db: Database) -> int:
    async with db.tx() as s:
        await s.execute(
            update(Music).where(Music.processing_status == "failed").values(processing_status="queued"))
        result = await s.execute(
            update(Music).where(Music.download_status == "failed")
            .values(download_status="pending", attempts=0, next_attempt_at=utcnow(), error=None))
        return result.rowcount


async def failed(db: Database, limit: int = 10) -> list[Music]:
    async with db.read() as s:
        return list(await s.scalars(
            select(Music).where(Music.download_status == "failed").order_by(Music.id.desc()).limit(limit)))


async def stats(db: Database) -> dict:
    async with db.read() as s:
        by_status = {
            status: (count, size or 0)
            for status, count, size in await s.execute(
                select(Music.processing_status, func.count(), func.sum(Music.file_size))
                .group_by(Music.processing_status))
        }
        staged = (await s.execute(
            select(func.count(), func.sum(Music.file_size)).where(Music.download_status == "done"))).one()
        failed_count = await s.scalar(select(func.count()).where(Music.download_status == "failed"))
        artists = await s.scalar(select(func.count(func.distinct(Music.artist))).where(READY, Music.artist != ""))
        albums = await s.scalar(select(func.count(func.distinct(Music.album))).where(READY, Music.album != ""))
        scanned = await s.scalar(select(func.sum(Channel.scanned))) or 0
        last_sync = await s.scalar(select(func.max(Channel.last_sync_at)))
    ready = by_status.get("ready", (0, 0))
    return {
        "messages_scanned": scanned,
        "detected": sum(count for count, _ in by_status.values()),
        "ready": ready[0],
        "total_bytes": int(ready[1]),
        "pending": by_status.get("queued", (0, 0))[0],
        "failed": failed_count,
        "duplicates": by_status.get("duplicate", (0, 0))[0],
        "artists": artists,
        "albums": albums,
        "staged_files": staged[0],
        "staged_bytes": int(staged[1] or 0),
        "last_sync_at": last_sync,
    }


def unacknowledged(device_id: int):
    """Ready music the device has not confirmed yet."""
    return (
        select(Music)
        .outerjoin(DeviceFile, and_(DeviceFile.music_id == Music.id, DeviceFile.device_id == device_id))
        .where(READY, DeviceFile.music_id.is_(None))
    )


async def device_progress(s: AsyncSession, device_id: int) -> dict:
    async def total(stmt) -> tuple[int, int]:
        sub = stmt.subquery()
        count, size = (await s.execute(select(func.count(), func.sum(sub.c.file_size)))).one()
        return count, int(size or 0)

    done = await total(select(Music).join(DeviceFile).where(DeviceFile.device_id == device_id))
    pending = await total(unacknowledged(device_id))
    return {
        "downloaded_count": done[0], "downloaded_bytes": done[1],
        "pending_count": pending[0], "pending_bytes": pending[1],
    }


async def apply_retention(db: Database, files_dir: Path, days: int, idle_days: int) -> int:
    """Removes staged files that every active device confirmed at least `days` ago."""
    if days <= 0:
        return 0
    now = utcnow()
    async with db.tx() as s:
        devices = list(await s.scalars(
            select(Device.id).where(~Device.revoked, Device.last_seen_at > now - timedelta(days=idle_days))))
        if not devices:
            return 0
        confirmed = (
            select(DeviceFile.music_id)
            .where(DeviceFile.device_id.in_(devices), DeviceFile.acknowledged_at <= now - timedelta(days=days))
            .group_by(DeviceFile.music_id)
            .having(func.count() == len(devices))
        )
        rows = list(await s.scalars(
            select(Music).where(READY, Music.download_status == "done", Music.id.in_(confirmed))))
        paths = [music.path for music in rows]
        for music in rows:
            music.path, music.download_status = None, "evicted"
    for path in paths:
        (files_dir / path).unlink(missing_ok=True)
    return len(paths)


async def prune_errors(db: Database, keep: int = 1000) -> None:
    async with db.tx() as s:
        edge = await s.scalar(select(ErrorLog.id).order_by(ErrorLog.id.desc()).offset(keep).limit(1))
        if edge:
            await s.execute(delete(ErrorLog).where(ErrorLog.id <= edge))
