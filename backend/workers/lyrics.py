import asyncio
import logging
from datetime import timedelta

import aiohttp
from sqlalchemy import func, or_, select

from backend.config import Settings
from backend.database.db import Database, next_revision
from backend.database.models import Lyrics, Music, utcnow
from backend.services import library, transcribe

log = logging.getLogger(__name__)
MAX_ATTEMPTS = 5
# How the owner sees the rows; "missing" means: not in the free database, waits for speech recognition.
STATUSES = ("done", "missing", "none", "failed")


class LyricsWorker:
    """Gives every ready song a synced text, newest first. The lyrics table is the persistent queue."""

    def __init__(self, settings: Settings, db: Database, downloader, notify):
        self.settings, self.db, self.downloader, self.notify = settings, db, downloader, notify
        self.wake = asyncio.Event()

    async def run(self) -> None:
        async with transcribe.session() as http:
            while True:
                self.wake.clear()
                delay = 30.0
                try:
                    if await self.step(http):
                        delay = 0.5  # LRCLIB asks for unhurried, sequential requests
                except transcribe.Busy as e:
                    delay = e.seconds
                except (aiohttp.ClientConnectionError, asyncio.TimeoutError) as e:
                    log.warning("lyrics service is unreachable: %s", e)
                    delay = 120.0
                except Exception as e:
                    await self.db.log_error("lyrics", e)
                try:
                    await asyncio.wait_for(self.wake.wait(), delay)
                except asyncio.TimeoutError:
                    pass

    async def key(self) -> str | None:
        return None if await self.db.get("lyrics_blocked") else await self.db.get_secret("lyrics_key")

    async def step(self, http) -> bool:
        """Handles one song; False when there is nothing to do."""
        if await self.db.get("lyrics_off") == "1":
            return False
        key = await self.key()
        wanted = ["pending", "missing"] if key else ["pending"]
        async with self.db.read() as s:
            row = (await s.execute(
                select(Music, Lyrics.status).outerjoin(Lyrics, Lyrics.music_id == Music.id)
                .where(library.READY, or_(Lyrics.music_id.is_(None), Lyrics.status.in_(wanted) & (Lyrics.next_attempt_at <= utcnow())))
                .order_by(Music.published_at.desc(), Music.id.desc()).limit(1))).first()
        if row is None:
            return False
        music, status = row
        try:
            if status != "missing":
                found = await transcribe.find(http, music.title, music.artist, music.duration)
                await self.save(music.id, "done" if found else "missing", **(found or {}))
            else:
                await self.listen(http, key, music)
        except transcribe.KeyRejected as e:
            await self.db.set("lyrics_blocked", "1")
            await self.db.log_error("lyrics", str(e))
            await self.notify("⚠️ Subtitr yaratish to'xtadi: kalit noto'g'ri yoki limiti tugagan. "
                              "«📝 Subtitrlar» bo'limida yangi kalit kiriting yoki qayta urinib ko'ring.")
        except transcribe.TooBig as e:
            await self.save(music.id, "failed", error=str(e))
        except (ValueError, KeyError, aiohttp.ClientResponseError, OSError) as e:
            if isinstance(e, aiohttp.ClientConnectionError):
                raise
            await self.retry(music.id, status or "pending", str(e))
        return True

    async def listen(self, http, key: str, music: Music) -> None:
        path = self.settings.files_dir / music.path if music.path else None
        if path is None or not path.is_file():
            await library.request_file(self.db, music.id)
            self.downloader.wake.set()
            await self.retry(music.id, "missing", "fayl serverda yo'q")
            return
        found = await transcribe.transcribe(http, key, path, music.mime_type)
        await self.save(music.id, "done" if found["text"] else "none", **found)

    async def save(self, music_id: int, status: str, source="", language="", text="", error=None) -> None:
        async with self.db.tx() as s:
            music = await s.scalar(select(Music).where(Music.id == music_id, library.READY))
            if music is None:
                return
            row = await s.get(Lyrics, music_id)
            if row is None:
                s.add(row := Lyrics(music_id=music_id))
            row.status, row.error, row.next_attempt_at = status, error, utcnow()
            if text:
                row.source, row.language, row.text, row.attempts = source, language, text, 0
                music.lyrics_version += 1
                music.revision = await next_revision(s)  # phones learn about it from the change feed

    async def retry(self, music_id: int, status: str, error: str) -> None:
        async with self.db.tx() as s:
            row = await s.get(Lyrics, music_id)
            if row is None:
                s.add(row := Lyrics(music_id=music_id, attempts=0))
            row.attempts += 1
            row.error = error[:1000]
            row.status = "failed" if row.attempts >= MAX_ATTEMPTS else status
            row.next_attempt_at = utcnow() + timedelta(seconds=60 * 2**row.attempts)

    # --- owner commands ---

    async def set_key(self, key: str | None) -> None:
        if key:
            await self.db.set_secret("lyrics_key", key)
        else:
            await self.db.set("lyrics_key", None)
        await self.db.set("lyrics_blocked", None)
        self.wake.set()

    async def again(self, music_id: int) -> bool:
        """Listens to this song even if it has a text already: the found one may be wrong."""
        if await self.key() is None:
            return False
        await self.reset([music_id])
        return True

    async def reset(self, ids: list[int] | None = None) -> None:
        """Queues the given songs, or every failed one, for speech recognition."""
        async with self.db.tx() as s:
            where = Lyrics.music_id.in_(ids) if ids else Lyrics.status == "failed"
            rows = {row.music_id: row for row in await s.scalars(select(Lyrics).where(where))}
            for music_id in ids or rows:
                if music_id not in rows:
                    s.add(rows.setdefault(music_id, Lyrics(music_id=music_id)))
                rows[music_id].status, rows[music_id].attempts, rows[music_id].next_attempt_at = "missing", 0, utcnow()
        await self.db.set("lyrics_blocked", None)
        self.wake.set()

    async def stats(self) -> dict:
        async with self.db.read() as s:
            counts = dict((await s.execute(
                select(Lyrics.status, func.count()).join(Music).where(library.READY).group_by(Lyrics.status))).tuples().all())
            total = await s.scalar(select(func.count()).where(library.READY))
            seconds = await s.scalar(select(func.sum(Music.duration)).join(Lyrics).where(library.READY, Lyrics.status == "missing"))
        return {**{name: counts.get(name, 0) for name in STATUSES},
                "queued": total - sum(counts.get(name, 0) for name in STATUSES), "missing_seconds": seconds or 0}
