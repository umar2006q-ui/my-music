import asyncio
import logging
import re
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field

from telethon import TelegramClient, errors
from telethon.sessions import StringSession
from telethon.tl import types
from telethon.tl.types import InputPeerChannel

from backend.database.db import Database
from backend.database.models import Channel

log = logging.getLogger(__name__)
LOGIN_TIMEOUT = 300
# Public, invite and private post links; a bare word is not enough, it could be anything the owner typed.
CHANNEL_LINK = re.compile(
    r"\b(?:t|telegram)\.me/(?:c/(?P<id>\d+)|(?:\+|joinchat/)(?P<invite>[\w-]+)|(?:s/)?(?P<name>[A-Za-z]\w{3,}))"
    r"|^@(?P<at>[A-Za-z]\w{3,})$")


def make_client(session: str, api_id: int, api_hash: str) -> TelegramClient:
    return TelegramClient(
        StringSession(session), api_id, api_hash,
        device_model="MY MUSIC", app_version="1.0", flood_sleep_threshold=60,
    )


class LoginError(Exception):
    """Message is safe to show to the owner."""


_LOGIN_ERRORS = {
    errors.ApiIdInvalidError: "API ID yoki API Hash noto'g'ri.",
    errors.PhoneNumberInvalidError: "Telefon raqami noto'g'ri. Namuna: +998901234567",
    errors.PhoneNumberBannedError: "Bu raqam Telegram tomonidan bloklangan.",
    errors.PhoneNumberUnoccupiedError: "Bu raqamda Telegram akkaunti yo'q.",
    errors.PhoneCodeInvalidError: "Kod noto'g'ri.",
    errors.PhoneCodeExpiredError: "Kod eskirgan. Ulanishni boshidan boshlang.",
    errors.PasswordHashInvalidError: "2FA parol noto'g'ri.",
}


@dataclass
class PendingLogin:
    client: TelegramClient
    phone: str = ""
    code_hash: str = ""
    timer: asyncio.Task | None = None
    qr_task: asyncio.Task | None = field(default=None)


class TelegramService:
    """The owner's personal account over MTProto. Unrelated to the bot token."""

    def __init__(self, db: Database, client_factory=make_client):
        self.db = db
        self.factory = client_factory
        self.client: TelegramClient | None = None
        self.pending: PendingLogin | None = None
        self.on_client: Callable[[TelegramClient], None] = lambda client: None
        self.notify: Callable[[str], Awaitable[None]] = _ignore
        self._connect_lock = asyncio.Lock()

    @property
    def connected(self) -> bool:
        return bool(self.client and self.client.is_connected())

    # --- API credentials ---

    async def credentials(self) -> tuple[int, str] | None:
        api_id, api_hash = await self.db.get_secret("api_id"), await self.db.get_secret("api_hash")
        return (int(api_id), api_hash) if api_id and api_hash else None

    async def set_credentials(self, api_id: int, api_hash: str) -> None:
        await self.db.set_secret("api_id", str(api_id))
        await self.db.set_secret("api_hash", api_hash)

    # --- connection ---

    async def ensure_connected(self) -> bool:
        """Connects the stored session; safe to call repeatedly."""
        async with self._connect_lock:
            if self.connected:
                return True
            if self.client is None:
                session, creds = await self.db.get_secret("session"), await self.credentials()
                if not session or not creds:
                    return False
                client = self.factory(session, *creds)
            else:
                client = self.client
            await client.connect()
            if not await client.is_user_authorized():
                await client.disconnect()
                self.client = None
                await self.db.set("session", None)
                await self.notify("⚠️ Telegram sessiyasi bekor qilingan. Akkauntni qayta ulang.")
                return False
            if self.client is None:
                self.client = client
                self.on_client(client)
            return True

    async def supervise(self) -> None:
        while True:
            try:
                await self.ensure_connected()
            except (OSError, asyncio.TimeoutError) as e:
                log.warning("telegram is unreachable: %s", e)
            except Exception as e:
                await self.db.log_error("telegram", e)
            await asyncio.sleep(20)

    async def stop(self) -> None:
        await self.cancel_login()
        if self.client:
            await self.client.disconnect()

    async def logout(self) -> None:
        if self.client is None and await self.db.get("session"):
            await self.ensure_connected()
        client, self.client = self.client, None
        await self.db.set("session", None)
        if client:
            await client.log_out()

    # --- login wizard ---

    async def begin_login(self, on_expire: Callable[[], Awaitable[None]]) -> None:
        await self.cancel_login()
        creds = await self.credentials()
        if creds is None:
            raise LoginError("Avval API ID va API Hash kiriting.")
        self.pending = PendingLogin(self.factory("", *creds))
        self.pending.timer = asyncio.create_task(self._expire(self.pending, on_expire))
        await self._guard(self.pending.client.connect())

    async def _expire(self, login: PendingLogin, on_expire) -> None:
        await asyncio.sleep(LOGIN_TIMEOUT)
        if self.pending is login:
            login.timer = None  # cancel_login must not cancel this very task
            await self.cancel_login()
            await on_expire()

    async def cancel_login(self) -> None:
        login, self.pending = self.pending, None
        if login is None:
            return
        for task in (login.timer, login.qr_task):
            if task:
                task.cancel()
        await login.client.disconnect()

    def _login(self) -> PendingLogin:
        if self.pending is None:
            raise LoginError("Ulanish vaqti tugagan. Boshidan boshlang.")
        return self.pending

    async def _guard(self, call):
        try:
            return await call
        except errors.SessionPasswordNeededError:
            raise
        except errors.FloodWaitError as e:
            raise LoginError(f"Telegram cheklovi: {e.seconds} soniyadan keyin urinib ko'ring.") from None
        except tuple(_LOGIN_ERRORS) as e:
            raise LoginError(next(text for kind, text in _LOGIN_ERRORS.items() if isinstance(e, kind))) from None
        except (OSError, asyncio.TimeoutError):
            raise LoginError("Telegram serveriga ulanib bo'lmadi. Qayta urinib ko'ring.") from None

    async def send_code(self, phone: str) -> None:
        login = self._login()
        sent = await self._guard(login.client.send_code_request(phone))
        login.phone, login.code_hash = phone, sent.phone_code_hash

    async def submit_code(self, code: str) -> bool:
        """True when signed in, False when the 2FA password is needed."""
        login = self._login()
        try:
            await self._guard(login.client.sign_in(login.phone, code, phone_code_hash=login.code_hash))
        except errors.SessionPasswordNeededError:
            return False
        await self._finish(login)
        return True

    async def submit_password(self, password: str) -> None:
        login = self._login()
        await self._guard(login.client.sign_in(password=password))
        await self._finish(login)

    async def start_qr(self, show: Callable[[str], Awaitable[None]], done: Callable[[bool], Awaitable[None]]) -> None:
        """Shows a fresh QR each time one expires; done(True) on success, done(False) if 2FA is needed."""
        login = self._login()
        qr = await self._guard(login.client.qr_login())
        await show(qr.url)

        async def wait() -> None:
            while True:
                try:
                    await qr.wait()
                    break
                except asyncio.TimeoutError:
                    await qr.recreate()
                    await show(qr.url)
                except errors.SessionPasswordNeededError:
                    await done(False)
                    return
            login.qr_task = None  # _finish must not cancel this very task
            await self._finish(login)
            await done(True)

        async def run() -> None:
            try:
                await wait()
            except Exception as e:
                await self.db.log_error("qr-login", e)

        login.qr_task = asyncio.create_task(run())

    async def _finish(self, login: PendingLogin) -> None:
        me = await login.client.get_me()
        old, self.client = self.client, None
        await self.db.set_secret("session", login.client.session.save())
        if await self.db.get("account_id") != str(me.id):
            # Channel access hashes belong to one account.
            await self.db.set("channel_id", None)
            await self.db.set("account_id", str(me.id))
        await self.db.set("account_name", " ".join(filter(None, [me.first_name, me.last_name])))
        self.pending = None
        for task in (login.timer, login.qr_task):
            if task:
                task.cancel()
        self.client = login.client
        self.on_client(login.client)
        if old:
            try:
                await old.log_out()
            except Exception as e:
                await self.db.log_error("telegram", e)

    # --- channels ---

    async def select_channel(self, link: str) -> Channel:
        """Opens exactly the channel the owner linked to; never joins anything."""
        if not self.connected:
            raise LoginError("Avval Telegram akkauntni ulang.")
        try:
            found = await self._guard(self._resolve(link))
        except (errors.RPCError, ValueError):
            found = None
        if not isinstance(found, types.Channel):
            raise LoginError("Kanal topilmadi yoki unga ruxsat yo'q. Yopiq kanal bo'lsa, ulangan akkaunt unga a'zo bo'lsin.")
        async with self.db.tx() as s:
            channel = await s.get(Channel, found.id)
            if channel is None:
                channel = Channel(id=found.id, status="idle", last_message_id=0, scanned=0)
                s.add(channel)
            channel.access_hash, channel.title = found.access_hash, found.title[:512]
        await self.db.set("channel_id", str(found.id))
        return channel

    async def _resolve(self, link: str):
        match = CHANNEL_LINK.search(link.strip())
        if match is None:
            raise LoginError("Bu kanal havolasi emas. Namuna: https://t.me/kanal_nomi yoki https://t.me/+AbCd…")
        if match["id"]:  # a private post link carries no access hash, only the account's own chats have it
            async for d in self.client.iter_dialogs():
                if d.is_channel and d.entity.id == int(match["id"]):
                    return d.entity
            return None
        return await self.client.get_entity(
            f"https://t.me/+{match['invite']}" if match["invite"] else f"@{match['name'] or match['at']}")

    async def selected_channel(self) -> Channel | None:
        channel_id = await self.db.get("channel_id")
        if not channel_id:
            return None
        async with self.db.read() as s:
            return await s.get(Channel, int(channel_id))

    async def can_read(self, channel: Channel) -> bool:
        try:
            await self.client.get_messages(peer(channel), limit=1)
            return True
        except (errors.RPCError, ValueError):
            return False


def peer(channel: Channel) -> InputPeerChannel:
    return InputPeerChannel(channel.id, channel.access_hash)


async def _ignore(_: str) -> None:
    pass
