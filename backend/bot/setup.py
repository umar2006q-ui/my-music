import logging

from aiogram import BaseMiddleware, Bot, Dispatcher
from aiogram.types import ErrorEvent, Message, Update

from backend.app import App
from backend.bot import account, admin, ui

log = logging.getLogger(__name__)
MENU_TEXTS = {text for row in ui.MENU for text in row}


class OwnerOnly(BaseMiddleware):
    """Runs before every handler: only the owner, only in a private chat."""

    def __init__(self, owner_id: int):
        self.owner_id = owner_id

    async def __call__(self, handler, event: Update, data):
        user, chat = data.get("event_from_user"), data.get("event_chat")
        if user and user.id == self.owner_id and chat and chat.type == "private":
            return await handler(event, data)
        log.warning("rejected user %s", user.id if user else None)
        if event.message and chat.type == "private":
            await event.message.answer("Bu shaxsiy bot. Sizda ruxsat yo'q.")
        elif event.callback_query:
            await event.callback_query.answer("Ruxsat yo'q", show_alert=True)


class MenuResets(BaseMiddleware):
    """A menu button or command always leaves the dialog that was waiting for input."""

    async def __call__(self, handler, event: Message, data):
        if event.text and (event.text in MENU_TEXTS or event.text.startswith("/start")):
            await data["state"].clear()
            data["raw_state"] = None
            await data["app"].tg.cancel_login()
        return await handler(event, data)


def create_dispatcher(app: App) -> Dispatcher:
    dp = Dispatcher(app=app)
    dp.update.outer_middleware(OwnerOnly(app.settings.owner_id))
    dp.message.outer_middleware(MenuResets())
    for router in (account.router, admin.router):
        router._parent_router = None  # routers are module-level; a restart builds a new dispatcher
        dp.include_router(router)

    @dp.errors()
    async def failed(event: ErrorEvent):
        await app.db.log_error("bot", event.exception)
        update = event.update
        target = update.message or (update.callback_query and update.callback_query.message)
        if isinstance(target, Message):
            await target.answer("⚠️ Amal bajarilmadi. Tafsilot «Xatolar jurnali» bo'limida.")
        return True

    return dp


def attach_notifications(app: App, bot: Bot) -> None:
    async def send(text: str) -> None:
        await bot.send_message(app.settings.owner_id, text)

    app.send = send
