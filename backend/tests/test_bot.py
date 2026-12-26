"""Drives the real dispatcher with Telegram updates; only the HTTP session to Telegram is replaced."""
import asyncio
import itertools
import sqlite3
from datetime import datetime, timezone

import pytest
from aiogram import Bot
from aiogram.client.session.base import BaseSession
from aiogram.methods import AnswerCallbackQuery, DeleteMessage, GetFile, SendDocument, SendMessage, SendPhoto
from aiogram.types import CallbackQuery, Chat, Document, File, Message, Update, User

from backend.app import App
from backend.bot import account, admin, ui
from backend.bot.setup import create_dispatcher
from backend.services import backup, devices
from backend.tests.conftest import OWNER, PG, import_all, rows
from backend.tests.fakes import CHANNEL, LINK

ids = itertools.count(1)


class FakeSession(BaseSession):
    def __init__(self):
        super().__init__()
        self.calls, self.file = [], b""

    async def make_request(self, bot, method, timeout=None):
        self.calls.append(method)
        if isinstance(method, (DeleteMessage, AnswerCallbackQuery)):
            return True
        if isinstance(method, GetFile):
            return File(file_id="f", file_unique_id="f", file_path="x")
        if isinstance(method, SendDocument):
            self.file = method.document.path.read_bytes()
        return message("bot", OWNER).as_(bot)

    async def stream_content(self, *args, **kwargs):
        yield self.file

    async def close(self):
        pass


def message(text, user_id, **extra):
    return Message(message_id=next(ids), date=datetime.now(timezone.utc), text=text,
                   chat=Chat(id=user_id, type=extra.pop("chat_type", "private")),
                   from_user=User(id=user_id, is_bot=False, first_name="U"), **extra)


class Driver:
    def __init__(self, app: App):
        self.session = FakeSession()
        self.bot, self.dp = Bot("123456:TEST", session=self.session), create_dispatcher(app)

    async def feed(self, **update) -> str:
        """Returns the text of everything the bot said in response."""
        start = len(self.session.calls)
        await self.dp.feed_update(self.bot, Update(update_id=next(ids), **update))
        self.last = self.session.calls[start:]
        return "\n".join(filter(None, (getattr(c, "text", None) for c in self.last)))

    async def say(self, text, user=OWNER, **extra):
        return await self.feed(message=message(text, user, **extra))

    async def tap(self, data, user=OWNER):
        return await self.feed(callback_query=CallbackQuery(
            id="1", from_user=User(id=user, is_bot=False, first_name="U"), chat_instance="1", data=data,
            message=message("bot", user)))

    def callbacks(self) -> list[str]:
        markups = [getattr(c, "reply_markup", None) for c in self.last]
        return [b.callback_data for m in markups for row in getattr(m, "inline_keyboard", []) for b in row]


@pytest.fixture
def bot(app):
    return Driver(app)


async def connect(bot, code="12345"):
    await bot.say(ui.CONNECT)
    await bot.say("12345")
    await bot.say("ab" * 16)
    await bot.tap("login:phone")
    await bot.say("+998 90 123-45-67")
    for digit in code:
        await bot.tap(f"code:{digit}")
    return await bot.tap("code:ok")


async def test_strangers_and_groups_are_rejected(app, bot):
    for text in (ui.CONNECT, ui.LIBRARY, "/start"):
        assert await bot.say(text, user=666) == "Bu shaxsiy bot. Sizda ruxsat yo'q."
    assert "ruxsat" in (await bot.tap("dev:pair", user=666)).lower()
    assert await app.db.get("pairing") is None
    assert await bot.say(ui.LIBRARY, chat_type="group") == ""


async def test_connect_by_phone(app, bot, tmp_path):
    assert "Ulandi: Test" in await connect(bot)
    assert app.tg.connected
    stored = {key: await app.db.get(key) for key in ("api_id", "api_hash", "session")}
    assert await app.db.get_secret("api_hash") == "ab" * 16
    for plain in ("12345", "ab" * 16, await app.db.get_secret("session")):
        assert plain not in stored.values()  # only ciphertext in the database


async def test_secrets_are_deleted_from_the_chat(bot):
    await bot.say(ui.CONNECT)
    for secret in ("12345", "ab" * 16):
        await bot.say(secret)
        assert any(isinstance(c, DeleteMessage) for c in bot.last)


async def test_two_step_verification(app, bot, world):
    world.password = "parol"
    assert "2FA" in await connect(bot)
    assert "noto'g'ri" in await bot.say("xato")
    assert any(isinstance(c, DeleteMessage) for c in bot.last)
    assert "Ulandi" in await bot.say("parol")
    assert app.tg.connected


async def test_wrong_code_then_right_code(bot):
    assert "Kod noto'g'ri" in await connect(bot, "11111")
    for digit in "123459":
        await bot.tap(f"code:{digit}")
    await bot.tap("code:del")
    assert "Ulandi" in await bot.tap("code:ok")


async def test_code_typed_as_text_is_refused(bot):
    await connect(bot, "")
    assert "tugmalardan" in await bot.say("12345")


async def test_invalid_input_and_bad_api_id(bot):
    await bot.say(ui.CONNECT)
    assert "raqamlardan" in await bot.say("abc")
    await bot.say("99999")
    assert "32 ta" in await bot.say("zz")
    await bot.say("ab" * 16)
    await bot.tap("login:phone")
    assert "API ID yoki API Hash" in await bot.say("+998901234567")


async def test_qr_login_renews_the_code(app, bot):
    await app.tg.set_credentials(12345, "0" * 32)
    await bot.tap("login:qr")
    async with asyncio.timeout(5):
        while not app.tg.connected:
            await asyncio.sleep(0.01)
    assert sum(isinstance(c, SendPhoto) for c in bot.session.calls) == 2


async def test_unfinished_login_expires(app, bot, monkeypatch):
    monkeypatch.setattr("backend.telegram.service.LOGIN_TIMEOUT", 0.05)
    await app.tg.set_credentials(12345, "0" * 32)
    await bot.tap("login:phone")
    await asyncio.sleep(0.2)
    assert app.tg.pending is None
    assert "vaqti tugadi" in bot.session.calls[-1].text


async def test_menu_button_leaves_the_wizard(app, bot):
    await app.tg.set_credentials(12345, "0" * 32)
    await bot.tap("login:phone")
    assert "Xatolar yo'q" in await bot.say(ui.ERRORS)
    assert app.tg.pending is None


async def test_channel_import_and_library(app, bot, world):
    world.add("Yulduz - Bahor.mp3")
    await connect(bot)
    assert "havolasini yuboring" in await bot.say(ui.CHANNEL)
    assert "Musiqam" in await bot.say(LINK)
    assert "eng eski" in await bot.say(ui.START)
    await app.collector.scan()
    await import_all(app)
    assert "Tayyor: 1" in await bot.say(ui.SYNC)
    assert "1 ta musiqa" in await bot.say(ui.LIBRARY)

    await bot.say(ui.SEARCH)
    assert "1 ta musiqa" in await bot.say("bahor")
    assert "Yulduz" in await bot.tap("m:1")
    await bot.tap("edit:title:1")
    assert "Saqlandi: Yulduz — Kuz" in await bot.say("Kuz")
    await bot.tap("del:1")
    assert "del!1" in bot.callbacks()
    assert "O'chirildi" in await bot.tap("del!1")
    assert (await rows(app))[0].processing_status == "deleted"


@pytest.mark.parametrize("link", [
    "https://t.me/musiqam", "t.me/musiqam/15", "https://t.me/s/musiqam?q=1", "@musiqam", "https://t.me/+Ab-c_1",
    "https://t.me/joinchat/Ab-c_1", f"https://t.me/c/{CHANNEL}/7", "Kanalim: https://t.me/musiqam"])
async def test_channel_link_forms(app, bot, link):
    await connect(bot)
    assert "Musiqam" in await bot.say(link)  # right after the login, without any button
    assert (await app.tg.selected_channel()).id == CHANNEL


@pytest.mark.parametrize("link", ["musiqam", "salom", "https://t.me/yoqkanal", "@dostim", "https://t.me/c/5/1",
                                  "https://t.me/+yopiq", "https://example.com/musiqam"])
async def test_wrong_channel_link_selects_nothing(app, bot, link):
    await connect(bot)
    await bot.tap("ch:list:0")
    assert "❌" in await bot.say(link)
    assert await app.tg.selected_channel() is None
    assert "Musiqam" in await bot.say(LINK)  # still waiting for the link


async def test_changing_the_channel_stops_the_old_queue(app, bot, world):
    world.add("a.mp3")
    await connect(bot)
    await bot.say(LINK)
    await app.collector.start()
    await app.collector.scan()
    await bot.say("@boshqa")
    assert await app.downloader.claim() is None
    await app.collector.start()  # and a channel left in the middle never blocks the report of the next one
    await bot.say(LINK)
    await import_all(app)
    assert any("Import tugadi: 1 ta" in text for text in app.sent)


async def test_every_menu_button_answers(app, bot):
    await connect(bot)
    for text in [t for row in ui.MENU for t in row]:
        assert await bot.say(text), text
    assert not any("bajarilmadi" in (getattr(c, "text", "") or "") for c in bot.session.calls)


async def test_every_menu_button_has_its_own_handler():
    used = {h.callback.__name__ for r in (account.router, admin.router) for h in r.message.handlers}
    assert {"connect", "account", "api_settings", "channel", "import_start", "import_pause", "import_resume",
            "sync_status", "show_library", "ask_search", "retry", "storage", "device_list", "health", "errors",
            "backup_menu", "disconnect"} <= used


async def test_pairing_link_registers_a_phone(app, bot, http):
    text = await bot.tap("dev:pair")
    link = next(line for line in text.splitlines() if line.startswith("https://"))
    url, code = link.split("#")
    assert url == "https://music.test"
    assert (await http.post("/device/register", json={"code": code, "name": "Tel"})).status_code == 201
    assert "Tel" in await bot.say(ui.DEVICES)
    await bot.tap("dev:rm!1")
    assert await devices.active(app.db) == []


async def test_disconnect_forgets_the_session(app, bot, world):
    await connect(bot)
    await bot.say(ui.DISCONNECT)
    await bot.tap("logout")
    assert await app.db.get("session") is None and not world.sessions and not app.tg.connected


@pytest.mark.skipif(bool(PG), reason="file backups are for SQLite")
async def test_backup_and_restore(app, bot, world, make_app):
    world.add("a.mp3")
    await connect(bot)
    await app.tg.select_channel(LINK)
    await import_all(app)
    epoch = await app.db.get("epoch")
    await bot.tap("bk:make")
    assert bot.session.file[:2] == b"\x1f\x8b"

    world.add("b.mp3")
    await app.collector.scan()
    assert len(await rows(app)) == 2
    good, bot.session.file = bot.session.file, b"garbage"
    document = Document(file_id="f", file_unique_id="f", file_size=100)
    await bot.tap("bk:restore")
    assert "❌" in await bot.feed(message=message(None, OWNER, document=document))
    assert not app.restart.is_set()
    bot.session.file = good
    assert "tekshirildi" in await bot.feed(message=message(None, OWNER, document=document))
    assert app.restart.is_set()

    await app.stop()
    assert backup.apply_pending(app.settings.db_file)
    restored = await make_app()
    assert len(await rows(restored)) == 1
    assert await restored.db.get("epoch") != epoch  # phones will re-read the feed
    assert await restored.tg.ensure_connected()  # the encrypted session came back too
    await restored.stop()


@pytest.mark.skipif(bool(PG), reason="file backups are for SQLite")
def test_foreign_database_is_refused(tmp_path):
    import gzip
    sqlite3.connect(tmp_path / "x.db").execute("CREATE TABLE t (a)").connection.close()
    (tmp_path / "x.gz").write_bytes(gzip.compress((tmp_path / "x.db").read_bytes()))
    with pytest.raises(backup.InvalidBackup):
        backup.stage_restore(tmp_path / "x.gz", tmp_path / "mymusic.db")
