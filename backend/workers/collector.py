import asyncio
import logging

from sqlalchemy import delete, select
from telethon import errors, events

from backend.database.db import Database
from backend.database.models import Channel, Music, utcnow
from backend.telegram.audio import detect_audio
from backend.telegram.service import TelegramService, peer

log = logging.getLogger(__name__)
BATCH = 100
RESCAN_SECONDS = 120


class Collector:
    """Walks the source channel oldest-first from a stored cursor.

    The history import and the live monitor are the same scan: after the import, Telethon events only make it
    faster, and the periodic scan picks up whatever was published while the server was offline.
    """

    def __init__(self, db: Database, tg: TelegramService, wake_downloads):
        self.db, self.tg, self.wake_downloads = db, tg, wake_downloads
        self.wake = asyncio.Event()
        tg.on_client = self.attach

    def attach(self, client) -> None:
        client.add_event_handler(self.on_message, events.NewMessage())
        client.add_event_handler(self.on_message, events.MessageEdited())
        client.add_event_handler(self.on_deleted, events.MessageDeleted())
        self.wake.set()

    # --- owner commands ---

    async def set_status(self, status: str, allowed: tuple[str, ...]) -> Channel | None:
        """Moves the selected channel to `status`; None when that makes no sense from its current state."""
        selected = await self.tg.selected_channel()
        if selected is None:
            return None
        async with self.db.tx() as s:
            channel = await s.get(Channel, selected.id)
            if channel.status not in allowed:
                return None
            channel.status = status
        self.wake.set()
        self.wake_downloads()
        return channel

    async def start(self) -> Channel | None:
        channel = await self.set_status("running", ("idle",))
        if channel:
            await self.db.set("import_report", "1")
        return channel

    async def pause(self) -> Channel | None:
        return await self.set_status("paused", ("running", "completed"))

    async def resume(self) -> Channel | None:
        return await self.set_status("running", ("paused",))

    async def cancel(self) -> bool:
        """Forgets progress and unfinished downloads; music that is already in the library stays."""
        selected = await self.tg.selected_channel()
        if selected is None:
            return False
        async with self.db.tx() as s:
            channel = await s.get(Channel, selected.id)
            channel.status, channel.last_message_id, channel.scanned = "idle", 0, 0
            await s.execute(delete(Music).where(
                Music.channel_id == channel.id, Music.processing_status == "queued", Music.download_status == "pending"))
        await self.db.set("import_report", None)
        return True

    # --- scanning ---

    async def run(self) -> None:
        while True:
            self.wake.clear()
            delay = RESCAN_SECONDS
            try:
                if self.tg.connected:
                    await self.scan()
            except errors.FloodWaitError as e:
                delay = e.seconds + 1
                log.warning("flood wait: %s s", e.seconds)
                await asyncio.sleep(delay)
                continue
            except (ConnectionError, asyncio.TimeoutError) as e:
                delay = 15
                log.warning("scan interrupted: %s", e)
            except Exception as e:
                await self.db.log_error("import", e)
            try:
                await asyncio.wait_for(self.wake.wait(), delay)
            except asyncio.TimeoutError:
                pass

    async def scan(self) -> None:
        channel = await self.tg.selected_channel()
        if channel is None or channel.status not in ("running", "completed"):
            return
        live = channel.status == "completed"
        batch = []
        async for message in self.tg.client.iter_messages(
            peer(channel), reverse=True, min_id=channel.last_message_id
        ):
            batch.append(message)
            if len(batch) == BATCH:
                if not await self.commit(channel.id, batch, live):
                    return
                batch = []
        if not await self.commit(channel.id, batch, live):
            return
        if not live and await self.set_status("completed", ("running",)):
            await self.tg.notify(f"✅ «{channel.title}» tarixi to'liq ko'rib chiqildi. Yangi musiqalar kuzatilmoqda.")

    async def commit(self, channel_id: int, batch: list, live: bool) -> bool:
        """Stores the found audio and the cursor in one transaction. False when the import was stopped meanwhile."""
        include_voice = await self.db.get("include_voice") == "1"
        async with self.db.tx() as s:
            channel = await s.get(Channel, channel_id)
            if channel.status not in ("running", "completed"):
                return False
            await self.ingest(s, channel_id, batch, live, include_voice)
            if batch:
                channel.last_message_id = max(channel.last_message_id, batch[-1].id)
                channel.scanned += len(batch)
            channel.last_sync_at = utcnow()
        self.wake_downloads()
        return True

    async def ingest(self, s, channel_id: int, messages: list, live: bool, include_voice: bool) -> None:
        found = [a for m in messages if (a := detect_audio(m, include_voice))]
        if not found:
            return
        known = set((await s.execute(
            select(Music.message_id, Music.document_id)
            .where(Music.channel_id == channel_id, Music.message_id.in_([a.message_id for a in found]))
        )).tuples())
        for audio in found:
            if (audio.message_id, audio.document_id) not in known:
                music = Music(channel_id=channel_id, live=live, album="", **vars(audio))
                music.refresh_search()
                s.add(music)

    # --- live events ---

    async def on_message(self, event) -> None:
        """An edit that swaps the file yields a new record; the old one is kept."""
        try:
            channel = await self.tg.selected_channel()
            if channel is None or event.chat_id != int(f"-100{channel.id}") or channel.status != "completed":
                return
            include_voice = await self.db.get("include_voice") == "1"
            async with self.db.tx() as s:
                await self.ingest(s, channel.id, [event.message], True, include_voice)
            self.wake_downloads()
        except Exception as e:
            await self.db.log_error("monitor", e)

    async def on_deleted(self, event) -> None:
        """Drops only work that has not started; music in the library outlives its Telegram post."""
        try:
            channel = await self.tg.selected_channel()
            if channel is None or event.chat_id != int(f"-100{channel.id}"):
                return
            async with self.db.tx() as s:
                await s.execute(delete(Music).where(
                    Music.channel_id == channel.id, Music.message_id.in_(event.deleted_ids),
                    Music.processing_status == "queued", Music.download_status == "pending"))
        except Exception as e:
            await self.db.log_error("monitor", e)
