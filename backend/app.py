import asyncio
import logging
import time

from backend.config import Settings
from backend.database.db import Database
from backend.security.crypto import Vault
from backend.services import library
from backend.telegram.service import TelegramService, make_client
from backend.workers.collector import Collector
from backend.workers.downloader import Downloader
from backend.workers.lyrics import LyricsWorker

log = logging.getLogger(__name__)


class App:
    """Owns every long-lived part of the backend; the bot and the API are two faces of it."""

    def __init__(self, settings: Settings, client_factory=make_client):
        self.settings = settings
        settings.data_dir.mkdir(parents=True, exist_ok=True)
        self.db = Database(settings.db_url, Vault(settings.master_key_file))
        self.tg = TelegramService(self.db, client_factory)
        self.downloader = Downloader(settings, self.db, self.tg)
        self.collector = Collector(self.db, self.tg, self.downloader.wake.set)
        self.lyrics = LyricsWorker(settings, self.db, self.downloader, self.notify)
        self.tg.notify = self.notify
        self.send = None  # set by the bot
        self.restart = asyncio.Event()
        self.tasks: dict[str, asyncio.Task] = {}
        self._started = time.monotonic()

    @property
    def uptime(self) -> int:
        return int(time.monotonic() - self._started)

    async def notify(self, text: str) -> None:
        """Best effort: a Telegram hiccup must not fail the work being reported."""
        if self.send:
            try:
                await self.send(text)
            except Exception as e:
                log.warning("notification failed: %s", e)

    async def retention_days(self) -> int:
        return int(await self.db.get("retention_days") or self.settings.retention_days)

    async def maintain(self) -> None:
        while True:
            try:
                await library.apply_retention(
                    self.db, self.settings.files_dir, await self.retention_days(), self.settings.token_idle_days)
                await library.prune_errors(self.db)
            except Exception as e:
                await self.db.log_error("maintenance", e)
            await asyncio.sleep(3600)

    async def start(self) -> None:
        await self.db.start()
        await self.downloader.prepare()
        jobs = {
            "telegram": self.tg.supervise(), "collector": self.collector.run(),
            "downloader": self.downloader.run(), "maintenance": self.maintain(),
            "lyrics": self.lyrics.run(),
        }
        self.tasks = {name: asyncio.create_task(job, name=name) for name, job in jobs.items()}

    def worker_health(self) -> dict[str, bool]:
        return {name: not task.done() for name, task in self.tasks.items()}

    async def stop(self) -> None:
        for task in self.tasks.values():
            task.cancel()
        await asyncio.gather(*self.tasks.values(), return_exceptions=True)
        await self.tg.stop()
        await self.db.engine.dispose()
