import os

import httpx
import pytest
from sqlalchemy import select, text, update

from backend.api.server import create_api
from backend.app import App
from backend.config import Settings
from backend.database.models import Base, Music, utcnow
from backend.services import devices, transcribe
from backend.tests.fakes import LINK, FakeClient, World

OWNER = 111
# The suite runs on SQLite; set TEST_DATABASE_URL to run it on PostgreSQL as well.
PG = os.environ.get("TEST_DATABASE_URL", "")


@pytest.fixture(autouse=True)
def no_internet(monkeypatch):
    for name in ("LRCLIB", "GROQ", "ELEVENLABS"):
        monkeypatch.setattr(transcribe, name, "http://127.0.0.1:9")


@pytest.fixture
def world():
    return World()


@pytest.fixture
def settings(tmp_path):
    return Settings(_env_file=None, bot_token="123456:TEST", owner_id=OWNER, public_url="https://music.test",
                    data_dir=tmp_path / "data", master_key_file=tmp_path / "keys" / "master.key",
                    database_url=PG, min_free_mb=0)


@pytest.fixture
def make_app(settings, world):
    """Builds an App as a fresh process would: same disk, same database."""

    async def make() -> App:
        app = App(settings, lambda *args: FakeClient(world, *args))
        app.sent = []

        async def send(message):
            app.sent.append(message)

        app.send = send
        await app.db.start()
        await app.downloader.prepare()
        return app

    return make


@pytest.fixture
async def app(make_app):
    app = await make_app()
    if PG:
        async with app.db.engine.begin() as conn:
            names = ", ".join(t.name for t in Base.metadata.sorted_tables)
            await conn.execute(text(f"TRUNCATE {names} RESTART IDENTITY CASCADE"))
        await app.db.start()
    yield app
    await app.stop()


async def _never():
    pass


async def login(app):
    await app.tg.set_credentials(12345, "0" * 32)
    await app.tg.begin_login(_never)
    await app.tg.send_code("+998901234567")
    assert await app.tg.submit_code("12345")
    await app.tg.select_channel(LINK)


@pytest.fixture
async def ready(app):
    """An app whose account is connected and channel selected."""
    await login(app)
    return app


async def drain(app, ignore_backoff=True):
    """Downloads everything in the queue, without waiting for retry delays."""
    for _ in range(200):
        if ignore_backoff:
            async with app.db.tx() as s:
                await s.execute(update(Music).where(Music.download_status == "pending").values(next_attempt_at=utcnow()))
        music = await app.downloader.claim()
        if music is None:
            return
        await app.downloader.process(music)
    raise AssertionError("the queue never drains")


async def import_all(app):
    await app.collector.start()
    await app.collector.scan()
    await drain(app)


async def rows(app) -> list[Music]:
    async with app.db.read() as s:
        return list(await s.scalars(select(Music).order_by(Music.message_id, Music.id)))


@pytest.fixture
async def http(app):
    transport = httpx.ASGITransport(create_api(app), raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test/api/v1") as client:
        yield client


@pytest.fixture
async def phone(app, http):
    """An API client with a registered device token."""
    code = await devices.create_pairing_code(app.db)
    answer = await http.post("/device/register", json={"code": code, "name": "Pixel"})
    http.headers["Authorization"] = f"Bearer {answer.json()['token']}"
    return http
