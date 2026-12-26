import hashlib
from types import SimpleNamespace

import pytest

from backend.database.models import Music
from backend.services import library
from backend.tests.conftest import drain, import_all, rows
from backend.tests.fakes import CHANNEL, mp3


def event(message, **extra):
    return SimpleNamespace(chat_id=int(f"-100{CHANNEL}"), message=message, **extra)


async def test_full_history_oldest_first(ready, world):
    for i in range(250):
        world.add(f"Artist - Song {i}.mp3") if i % 2 else world.add_text()
    await import_all(ready)
    channel = await ready.tg.selected_channel()
    assert (channel.status, channel.last_message_id, channel.scanned) == ("completed", 250, 250)
    found = await rows(ready)
    assert len(found) == 125 and all(m.processing_status == "ready" for m in found)
    assert [m.revision for m in found] == sorted(m.revision for m in found)  # processed chronologically
    for m in found:
        data = (ready.settings.files_dir / m.path).read_bytes()
        assert hashlib.sha256(data).hexdigest() == m.sha256 and len(data) == m.file_size
    assert any("Import tugadi: 125" in text for text in ready.sent)


async def test_embedded_tags_win_over_filename(ready, world):
    world.add("x - y.mp3", data=mp3(1, title="Real", artist="Band", album="LP"))
    await import_all(ready)
    [m] = await rows(ready)
    assert (m.title, m.artist, m.album) == ("Real", "Band", "LP")


async def test_same_file_twice_is_one_track(ready, world):
    for _ in range(3):
        world.add("a.mp3", data=mp3(7))
    await import_all(ready)
    assert [m.processing_status for m in await rows(ready)] == ["ready", "duplicate", "duplicate"]
    assert (await library.stats(ready.db))["duplicates"] == 2


async def test_interrupted_scan_resumes_from_cursor(ready, world, make_app):
    for i in range(230):
        world.add(f"{i}.mp3")
    world.scan_error_at = 215
    await ready.collector.start()
    with pytest.raises(ConnectionError):
        await ready.collector.scan()
    await ready.stop()

    restarted = await make_app()  # a new process on the same disk
    assert await restarted.tg.ensure_connected()
    await restarted.collector.scan()
    assert world.scans == [0, 200]
    assert len(await rows(restarted)) == 230
    assert (await restarted.tg.selected_channel()).status == "completed"
    await restarted.stop()


async def test_restart_requeues_running_download(ready, world, make_app):
    world.add("a.mp3")
    await ready.collector.start()
    await ready.collector.scan()
    assert (await ready.downloader.claim()).id
    await ready.stop()
    restarted = await make_app()
    await restarted.tg.ensure_connected()
    await drain(restarted)
    assert (await rows(restarted))[0].processing_status == "ready"
    await restarted.stop()


async def test_partial_download_continues(ready, world):
    world.add("big.mp3", data=mp3(1, frames=6000))  # ~2.5 MB, several chunks
    world.break_after = 1024 * 1024
    await import_all(ready)
    assert world.offsets == [0, 1024 * 1024]
    assert (await rows(ready))[0].processing_status == "ready"


async def test_pause_resume_cancel(ready, world):
    world.add("a.mp3")
    c = ready.collector
    assert await c.resume() is None  # nothing to resume
    await c.start()
    await c.scan()
    assert await c.pause()
    assert await ready.downloader.claim() is None
    world.add("b.mp3")
    await c.scan()
    assert len(await rows(ready)) == 1
    assert await c.resume()
    await c.scan()
    await drain(ready)
    assert len(await rows(ready)) == 2

    world.add("c.mp3")
    await c.scan()
    assert await c.cancel()
    channel = await ready.tg.selected_channel()
    assert (channel.status, channel.last_message_id) == ("idle", 0)
    assert len(await rows(ready)) == 2  # the library survives, the queue does not
    await import_all(ready)
    assert len(await rows(ready)) == 3  # and a second import adds no duplicates


async def test_completed_import_is_not_restarted(ready, world):
    world.add("a.mp3")
    await import_all(ready)
    assert await ready.collector.start() is None


async def test_live_message_event_is_idempotent(ready, world):
    await import_all(ready)
    message = world.add("Yangi - Qo'shiq.mp3")
    for _ in range(3):
        await ready.collector.on_message(event(message))
    await ready.collector.scan()
    await drain(ready)
    assert len(await rows(ready)) == 1
    assert [t for t in ready.sent if t.startswith("🎵")] == ["🎵 Yangi musiqa: Yangi — Qo'shiq"]


async def test_other_chats_are_ignored(ready, world):
    await import_all(ready)
    other = event(world.add("a.mp3"))
    other.chat_id = -100999
    await ready.collector.on_message(other)
    assert await rows(ready) == []


async def test_messages_missed_offline_are_found(ready, world):
    await import_all(ready)
    world.add("a.mp3")
    await ready.collector.scan()
    await drain(ready)
    assert (await rows(ready))[0].processing_status == "ready"


async def test_edited_and_deleted_messages(ready, world):
    first = world.add("a.mp3")
    await import_all(ready)
    await ready.collector.on_message(event(first))  # caption edit: nothing new
    swapped = world.add("a2.mp3", message_id=first.id, data=mp3(99))
    await ready.collector.on_message(event(swapped))
    await drain(ready)
    assert [m.processing_status for m in await rows(ready)] == ["ready", "ready"]

    waiting = world.add("b.mp3")
    await ready.collector.on_message(event(waiting))
    await ready.collector.on_deleted(event(None, deleted_ids=[first.id, waiting.id]))
    assert len(await rows(ready)) == 2  # unfinished work is dropped, the library is kept


async def test_failed_download_is_reported_and_retried(ready, world):
    message = world.add("a.mp3")
    good = world.files[message.document.id]
    world.files[message.document.id] = good[:-10]  # wrong size every time
    await import_all(ready)
    [m] = await rows(ready)
    assert (m.processing_status, m.download_status, m.attempts) == ("failed", "failed", 5)
    assert "hajmi mos emas" in m.error
    world.files[message.document.id] = good
    assert await library.retry_failed(ready.db) == 1
    await drain(ready)
    assert (await rows(ready))[0].processing_status == "ready"


async def test_flood_wait_postpones_without_using_an_attempt(ready, world):
    world.add("a.mp3")
    await ready.collector.start()
    await ready.collector.scan()
    world.flood = 500
    await drain(ready, ignore_backoff=False)
    [m] = await rows(ready)
    assert (m.download_status, m.attempts) == ("pending", 0) and m.next_attempt_at > m.created_at
    await drain(ready)
    assert (await rows(ready))[0].processing_status == "ready"


async def test_low_server_disk_pauses_downloads(ready, world):
    world.add("a.mp3")
    ready.settings.min_free_mb = 10**9
    await ready.collector.start()
    await ready.collector.scan()
    await drain(ready, ignore_backoff=False)
    [m] = await rows(ready)
    assert (m.download_status, m.attempts) == ("pending", 0)
    assert any("joy kam" in t for t in ready.sent)


async def test_deleted_track_does_not_come_back(ready, world):
    world.add("a.mp3")
    await import_all(ready)
    [m] = await rows(ready)
    path = ready.settings.files_dir / m.path
    assert await library.remove(ready.db, ready.settings.files_dir, m.id)
    assert not path.exists()
    await ready.collector.cancel()
    await import_all(ready)
    [m] = await rows(ready)
    assert m.processing_status == "deleted"


async def test_voice_setting(ready, world):
    world.add("", "audio/ogg", voice=True)
    await import_all(ready)
    assert await rows(ready) == []
    await ready.db.set("include_voice", "1")
    world.add("", "audio/ogg", voice=True)
    await ready.collector.scan()
    assert len(await rows(ready)) == 1


async def test_supervised_workers_process_everything(app, world):
    """The real background loops together, not single steps."""
    import asyncio

    from backend.tests.conftest import login
    for i in range(5):
        world.add(f"{i}.mp3")
    await app.start()
    await login(app)
    await app.collector.start()
    async with asyncio.timeout(10):
        while sum(m.processing_status == "ready" for m in await rows(app)) < 5:
            await asyncio.sleep(0.05)
    assert all(app.worker_health().values())
    async with app.db.read() as s:
        assert (await s.get(Music, 1)).download_status == "done"
