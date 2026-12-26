import asyncio
import hashlib
import logging
import os
import shutil
from datetime import timedelta
from pathlib import Path

from sqlalchemy import func, or_, select, update
from telethon import errors

from backend.config import Settings
from backend.database.db import Database, next_revision
from backend.database.models import Channel, Music, utcnow
from backend.services.metadata import read_tags
from backend.telegram.service import TelegramService, peer

log = logging.getLogger(__name__)
CHUNK = 512 * 1024
STALL_SECONDS = 120


class SourceGone(Exception):
    pass


class LowDisk(Exception):
    pass


class Downloader:
    """Works through the music rows with download_status='pending'; the table itself is the persistent queue."""

    def __init__(self, settings: Settings, db: Database, tg: TelegramService):
        self.settings, self.db, self.tg = settings, db, tg
        self.files = settings.files_dir
        self.parts = settings.data_dir / "partial"
        self.wake = asyncio.Event()
        self._low_disk_reported = False

    async def prepare(self) -> None:
        """Startup recovery: requeue interrupted work and notice files that vanished from disk."""
        self.files.mkdir(parents=True, exist_ok=True)
        self.parts.mkdir(parents=True, exist_ok=True)
        async with self.db.tx() as s:
            await s.execute(update(Music).where(Music.download_status == "downloading").values(download_status="pending"))
            for music in await s.scalars(select(Music).where(Music.download_status == "done")):
                if not (self.files / music.path).is_file():
                    music.download_status, music.path = "evicted", None

    async def run(self) -> None:
        async with asyncio.TaskGroup() as group:
            for _ in range(self.settings.download_workers):
                group.create_task(self._worker())

    async def _worker(self) -> None:
        while True:
            self.wake.clear()
            try:
                if self.tg.connected and (music := await self.claim()):
                    await self.process(music)
                    continue
            except Exception as e:
                await self.db.log_error("downloader", e)
            try:
                await asyncio.wait_for(self.wake.wait(), 15)
            except asyncio.TimeoutError:
                pass

    async def claim(self) -> Music | None:
        channel = await self.tg.selected_channel()
        source = channel.id if channel and channel.status != "paused" else 0
        async with self.db.tx() as s:
            music = await s.scalar(
                select(Music)
                .where(
                    Music.download_status == "pending",
                    Music.next_attempt_at <= utcnow(),
                    # A device waiting for an evicted file is served even while the import is paused or the channel was changed.
                    or_(Music.channel_id == source, Music.processing_status == "ready"),
                )
                .order_by(Music.live.desc(), Music.message_id)
                .limit(1)
            )
            if music:
                music.download_status = "downloading"
            return music

    async def process(self, music: Music) -> None:
        part = self.parts / f"{music.id}.{music.format}"
        try:
            await self.fetch(music, part)
            sha256 = await asyncio.to_thread(_sha256, part)
            tags = await asyncio.to_thread(read_tags, part)
            await self.finish(music.id, part, sha256, tags)
        except LowDisk:
            await self._postpone(music.id, 600)
            if not self._low_disk_reported:
                self._low_disk_reported = True
                await self.tg.notify("⚠️ Serverda joy kam: yuklash to'xtatildi. Joy ochilsa, o'zi davom etadi.")
        except errors.FloodWaitError as e:
            await self._postpone(music.id, e.seconds + 1)
        except (ConnectionError, asyncio.TimeoutError, asyncio.IncompleteReadError) as e:
            log.warning("download of %s interrupted: %s", music.id, e)
            await self._postpone(music.id, 30)
        except Exception as e:
            await self._fail(music.id, part, e)

    async def fetch(self, music: Music, part: Path) -> None:
        async with self.db.read() as s:
            channel = await s.get(Channel, music.channel_id)
        message = await self.tg.client.get_messages(peer(channel), ids=music.message_id)
        document = getattr(message, "document", None)
        if document is None or document.id != music.document_id:
            raise SourceGone("Telegramdagi xabar o'chirilgan yoki fayl almashtirilgan")

        have = part.stat().st_size if part.exists() else 0
        offset = min(have, music.file_size) // CHUNK * CHUNK
        free = shutil.disk_usage(self.parts).free
        if free - (music.file_size - offset) < self.settings.min_free_mb * 1024**2:
            raise LowDisk
        self._low_disk_reported = False

        with open(part, "r+b" if part.exists() else "wb") as f:
            f.seek(offset)
            f.truncate()
            loop = asyncio.get_running_loop()
            async with asyncio.timeout(STALL_SECONDS) as stall:
                async for chunk in self.tg.client.iter_download(message.media, offset=offset, request_size=CHUNK):
                    f.write(chunk)
                    stall.reschedule(loop.time() + STALL_SECONDS)
            f.flush()
            os.fsync(f.fileno())
        size = part.stat().st_size
        if size != music.file_size:
            part.unlink()
            raise ValueError(f"fayl hajmi mos emas: {size} / {music.file_size}")

    async def finish(self, music_id: int, part: Path, sha256: str, tags: dict) -> None:
        async with self.db.tx() as s:
            music = await s.get(Music, music_id)
            if music is None or music.processing_status == "deleted":  # removed by the owner meanwhile
                part.unlink()
                if music:
                    music.download_status = "none"
                return
            if music.processing_status != "ready":
                original = await s.scalar(
                    select(Music.id).where(Music.sha256 == sha256, Music.processing_status == "ready"))
                music.sha256 = sha256
                if original:
                    part.unlink()
                    music.processing_status, music.download_status = "duplicate", "none"
                    music.error = f"#{original} nusxasi"
                    music.live = False
                    await s.flush()
                    return
                if not music.metadata_edited:
                    for key, value in tags.items():
                        setattr(music, key, value)
                    music.refresh_search()
                music.processing_status = "ready"
                music.revision = await next_revision(s)
            elif music.sha256 != sha256:
                raise ValueError("qayta yuklangan fayl avvalgisidan farq qiladi")
            relative = Path(sha256[:2]) / f"{sha256}.{music.format}"
            (self.files / relative).parent.mkdir(exist_ok=True)
            os.replace(part, self.files / relative)
            music.path, music.download_status = str(relative), "done"
            music.synced_at, music.error, music.attempts = utcnow(), None, 0
            announce, music.live = music.live, False
        if announce:
            await self.tg.notify(f"🎵 Yangi musiqa: {music.artist or 'Noma’lum'} — {music.title}")
        await self._report_import()

    async def _report_import(self) -> None:
        if await self.db.get("import_report") != "1":
            return
        channel = await self.tg.selected_channel()
        if channel is None or channel.status != "completed":
            return
        async with self.db.read() as s:
            if await s.scalar(select(func.count()).where(
                    Music.channel_id == channel.id, Music.download_status.in_(["pending", "downloading"]))):
                return
            ready, failed = [
                await s.scalar(select(func.count()).where(Music.processing_status == status))
                for status in ("ready", "failed")
            ]
        await self.db.set("import_report", None)
        await self.tg.notify(f"🏁 Import tugadi: {ready} ta musiqa tayyor, {failed} ta xato.")

    async def _postpone(self, music_id: int, seconds: int) -> None:
        async with self.db.tx() as s:
            if music := await s.get(Music, music_id):
                music.download_status = "pending"
                music.next_attempt_at = utcnow() + timedelta(seconds=seconds)

    async def _fail(self, music_id: int, part: Path, error: Exception) -> None:
        async with self.db.tx() as s:
            music = await s.get(Music, music_id)
            if music is None:
                return
            music.attempts += 1
            music.error = str(error)[:1000]
            if music.attempts >= self.settings.max_attempts or isinstance(error, SourceGone):
                music.download_status = "failed"
                if music.processing_status == "queued":
                    music.processing_status = "failed"
                part.unlink(missing_ok=True)
            else:
                music.download_status = "pending"
                music.next_attempt_at = utcnow() + timedelta(seconds=30 * 2**music.attempts)
        await self.db.log_error("download", f"#{music_id} {music.filename}: {error}")
        await self._report_import()


def _sha256(path: Path) -> str:
    with open(path, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()
