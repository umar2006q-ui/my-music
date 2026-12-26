"""Runs the bot, the Telethon client, the workers and the API in one process: python -m backend.main"""
import asyncio
import contextlib
import logging
import signal

import uvicorn
from aiogram import Bot
from aiogram.exceptions import TelegramAPIError

from backend.api.server import create_api
from backend.app import App
from backend.bot.setup import attach_notifications, create_dispatcher
from backend.config import Settings
from backend.security.logs import setup_logging
from backend.services.backup import apply_pending

log = logging.getLogger("backend")


async def poll(dp, bot: Bot, app: App) -> None:
    """The bot being unreachable must not take the API down with it."""
    while True:
        try:
            await dp.start_polling(bot, handle_signals=False, close_bot_session=False)
            return
        except (TelegramAPIError, OSError) as e:
            await app.db.log_error("bot", e)
            await asyncio.sleep(15)


async def run(settings: Settings, stop: asyncio.Event) -> bool:
    """Returns True when the owner restored a backup and everything must start again."""
    if settings.db_file:
        apply_pending(settings.db_file)
    app = App(settings)
    bot = Bot(settings.bot_token.get_secret_value())
    attach_notifications(app, bot)
    await app.start()
    server = uvicorn.Server(uvicorn.Config(
        create_api(app), host=settings.api_host, port=settings.api_port, log_config=None, access_log=False))
    server.capture_signals = contextlib.nullcontext  # this module owns SIGTERM
    api = asyncio.create_task(server.serve())
    polling = asyncio.create_task(poll(create_dispatcher(app), bot, app))
    waiting = [asyncio.create_task(stop.wait()), asyncio.create_task(app.restart.wait())]
    try:
        await asyncio.wait([api, *app.tasks.values(), *waiting], return_when=asyncio.FIRST_COMPLETED)
        if not stop.is_set() and not app.restart.is_set():
            raise RuntimeError("a core service stopped unexpectedly")  # the container restarts us
        return app.restart.is_set()
    finally:
        server.should_exit = True
        for task in (polling, *waiting):
            task.cancel()
        await asyncio.gather(api, polling, *waiting, return_exceptions=True)
        await app.stop()
        await bot.session.close()




async def main() -> None:
    setup_logging()
    settings, stop = Settings(), asyncio.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        asyncio.get_running_loop().add_signal_handler(sig, stop.set)
    while await run(settings, stop):
        log.info("restarting after a restore")


if __name__ == "__main__":
    asyncio.run(main())
