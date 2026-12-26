import pytest
from sqlalchemy import select

from backend.bot import ui
from backend.database.models import Lyrics
from backend.services import transcribe
from backend.tests.conftest import import_all, rows
from backend.tests.fakes import lyrics_services
from backend.tests.test_bot import bot  # noqa: F401
from backend.workers.lyrics import MAX_ATTEMPTS

GROQ, ELEVEN = "gsk_" + "a" * 30, "sk_" + "b" * 30


@pytest.fixture
async def services(monkeypatch):
    async with lyrics_services() as (url, state):
        for name in ("LRCLIB", "GROQ", "ELEVENLABS"):
            monkeypatch.setattr(transcribe, name, url)
        yield state


async def texts(app) -> dict[int, Lyrics]:
    async with app.db.read() as s:
        return {row.music_id: row for row in await s.scalars(select(Lyrics))}


async def work(app, steps=10) -> None:
    async with transcribe.session() as http:
        for _ in range(steps):
            if not await app.lyrics.step(http):
                break


async def test_free_text_must_be_the_same_recording(ready, world, services):
    world.add("Artist - Song (Official Video) @kanal.mp3")
    world.add("Artist - Boshqa.mp3")
    world.add("nomsiz.mp3")  # without an artist nothing is asked: any answer would be a guess
    await import_all(ready)
    music = {m.title: m for m in await rows(ready)}
    before = max(m.revision for m in music.values())
    await work(ready)
    found = await texts(ready)
    song = next(m for m in music.values() if m.title.startswith("Song"))
    assert (found[song.id].status, found[song.id].text) == ("missing", "")  # 60 s against a file of about a second
    assert all(row.status == "missing" for row in found.values())
    assert [c["track_name"] for c in services["calls"]] == ["boshqa", "song"]
    assert max(m.revision for m in await rows(ready)) == before

    async with transcribe.session() as http:
        same = await transcribe.find(http, song.title, "ARTIST", 61)
        assert same["text"] == "[00:01.00] song"
        assert await transcribe.find(http, "Song", "Artist", 100) is None


@pytest.mark.parametrize("key, language, text", [
    (GROQ, "uzbek", "[00:01.50]Bahor keldi"), (ELEVEN, "jpn", "[00:00.14]春が来た。\n[00:00.90]花\n[00:03.00]が")])
async def test_listening_reaches_the_phone(ready, phone, world, services, key, language, text):
    world.add("Artist - Boshqa.mp3")
    await import_all(ready)
    await work(ready)
    assert (await phone.get("/music/1/lyrics")).status_code == 404
    assert (await phone.post("/music/1/lyrics")).status_code == 409
    cursor = (await phone.get("/sync/updates")).json()["cursor"]
    await ready.lyrics.set_key(key)
    await work(ready)
    items = (await phone.get(f"/sync/updates?cursor={cursor}")).json()["items"]
    assert [i["lyrics_version"] for i in items] == [1]
    body = (await phone.get("/music/1/lyrics")).json()
    assert (body["language"], body["text"]) == (language, text)
    assert services["calls"][-1]["bytes"] == items[0]["file_size"]

    assert (await phone.post("/music/1/lyrics")).status_code == 202
    await work(ready)
    assert (await rows(ready))[0].lyrics_version == 2


async def test_used_up_key_stops_everything_once(ready, world, services):
    world.add("A - B.mp3"); world.add("A - C.mp3")
    await import_all(ready)
    await ready.lyrics.set_key(ELEVEN)
    services["fail"] = (401, {"detail": {"code": "quota_exceeded"}})
    await work(ready)
    assert len([c for c in services["calls"] if "bytes" in c]) == 1
    assert len([m for m in ready.sent if "Subtitr" in m]) == 1
    services["fail"] = None
    await ready.lyrics.reset()
    await work(ready)
    assert {row.status for row in (await texts(ready)).values()} == {"done"}


async def test_limits_and_errors(ready, world, services, monkeypatch):
    world.add("A - B.mp3")
    await import_all(ready)
    await ready.lyrics.set_key(GROQ)
    services["fail"] = (429, {})
    with pytest.raises(transcribe.Busy) as e:
        await work(ready)
    assert e.value.seconds == 7
    assert (await texts(ready))[1].attempts == 0
    services["fail"] = (500, {})
    for _ in range(MAX_ATTEMPTS):
        async with ready.db.tx() as s:
            row = await s.get(Lyrics, 1)
            row.next_attempt_at = row.next_attempt_at.replace(year=2000)
        await work(ready)
    assert (await texts(ready))[1].status == "failed"
    monkeypatch.setattr(transcribe, "GROQ_MAX_BYTES", 10)
    await ready.lyrics.reset()
    await work(ready)
    assert "25 MB" in (await texts(ready))[1].error


async def test_missing_file_is_fetched_first(ready, world, services):
    world.add("A - B.mp3")
    await import_all(ready)
    music = (await rows(ready))[0]
    (ready.settings.files_dir / music.path).unlink()
    await ready.downloader.prepare()
    await ready.lyrics.set_key(GROQ)
    await work(ready)
    assert (await rows(ready))[0].download_status == "pending"
    assert (await texts(ready))[1].status == "missing"


async def test_bot_section(app, bot, services):  # noqa: F811
    assert "yoqilmagan" in await bot.say(ui.LYRICS)
    await bot.tap("lyr:key")
    assert "❌" in await bot.say("salom")
    assert "✅" in await bot.say(f" {GROQ} ")
    assert await app.lyrics.key() == GROQ
    assert GROQ not in await app.db.get("lyrics_key")
    assert "Groq" in await bot.say(ui.LYRICS)
    assert "o‘chirib" in await bot.tap("lyr:switch")
    assert "yoqilmagan" in await bot.tap("lyr:nokey")


async def test_phone_backup_prefers_another_phone(phone, app):
    from backend.services import devices
    empty, data = {"favorites": [], "playlists": []}, {"favorites": ["a" * 64], "playlists": [{"name": "Yo'l", "tracks": ["b" * 64]}]}
    assert (await phone.get("/device/backup")).status_code == 404
    assert (await phone.put("/device/backup", json=data)).status_code == 204
    _, token = await devices.register(app.db, await devices.create_pairing_code(app.db), "Yangi")
    new = {"Authorization": f"Bearer {token}"}
    await phone.put("/device/backup", json=empty, headers=new)
    assert (await phone.get("/device/backup", headers=new)).json() == data
    assert (await phone.put("/device/backup", json={"favorites": ["../x"], "playlists": []}, headers=new)).status_code == 422
