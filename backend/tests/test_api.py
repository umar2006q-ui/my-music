from datetime import timedelta

import pytest
from sqlalchemy import update

from backend.database.models import Device, DeviceFile, utcnow
from backend.services import devices, library
from backend.tests.conftest import drain, import_all, rows
from backend.tests.fakes import mp3

PROTECTED = ["/music", "/music/1", "/music/1/download", "/music/search?q=a", "/music/recent", "/music/1/metadata",
             "/sync/status", "/sync/updates", "/device/storage", "/library/stats", "/library/download-queue",
             "/system/status"]


@pytest.fixture
async def library_of_three(ready, world, phone):
    world.add("Shaxriyor - Дождь.mp3")
    world.add("Yulduz - Bahor.mp3")
    world.add("Yulduz - 100%_kuch.flac", "audio/flac")
    await import_all(ready)
    return phone


async def test_health_is_public_and_the_rest_is_not(http):
    assert (await http.get("/health")).json() == {"status": "ok"}
    for path in PROTECTED:
        assert (await http.get(path)).status_code == 401, path
        assert (await http.get(path, headers={"Authorization": "Bearer nope"})).status_code == 401, path
    assert (await http.delete("/music/1")).status_code == 401
    assert (await http.patch("/music/1/metadata", json={"title": "x"})).status_code == 401
    assert (await http.post("/device/acknowledge", json={"items": []})).status_code == 401


async def test_pairing_code_works_once_and_expires(app, http):
    code = await devices.create_pairing_code(app.db)
    assert (await http.post("/device/register", json={"code": "WRONGCODE1", "name": "x"})).status_code == 403
    assert (await http.post("/device/register", json={"code": code.lower(), "name": "x"})).status_code == 201
    assert (await http.post("/device/register", json={"code": code, "name": "x"})).status_code == 403
    code = await devices.create_pairing_code(app.db)
    stored = await app.db.get("pairing")
    await app.db.set("pairing", stored.split("|")[0] + "|1")
    assert (await http.post("/device/register", json={"code": code, "name": "x"})).status_code == 403


async def test_revoked_and_idle_tokens(app, phone):
    assert (await phone.get("/library/stats")).status_code == 200
    async with app.db.tx() as s:
        await s.execute(update(Device).values(last_seen_at=utcnow() - timedelta(days=91)))
    assert (await phone.get("/library/stats")).status_code == 401
    async with app.db.tx() as s:
        await s.execute(update(Device).values(last_seen_at=utcnow()))
    await devices.revoke(app.db, 1)
    assert (await phone.get("/library/stats")).status_code == 401


async def test_listing_filters_and_search(library_of_three):
    phone = library_of_three
    page = (await phone.get("/music?limit=2")).json()
    assert (page["total"], len(page["items"])) == (3, 2)
    assert [m["title"] for m in (await phone.get("/music?limit=2&offset=2")).json()["items"]] == ["Дождь"]
    assert (await phone.get("/music", params={"artist": "Yulduz"})).json()["total"] == 2
    assert (await phone.get("/music", params={"format": "flac"})).json()["total"] == 1
    for query, total in [("дождь", 1), ("YULDUZ bahor", 1), ("100%", 1), ("%", 1), ("yo'q", 0)]:
        assert (await phone.get("/music/search", params={"q": query})).json()["total"] == total, query
    assert (await phone.get("/music/recent?limit=1")).json()["items"][0]["artist"] == "Yulduz"
    assert (await phone.get("/music?limit=0")).status_code == 422
    assert (await phone.get("/music/999")).status_code == 404


async def test_download_with_range_and_hash(library_of_three, world):
    phone = library_of_three
    music = (await phone.get("/music/1")).json()
    full = await phone.get("/music/1/download")
    assert full.content == world.files[world.messages[1].document.id]
    assert full.headers["x-content-sha256"] == music["sha256"] and full.headers["etag"] == f'"{music["sha256"]}"'
    part = await phone.get("/music/1/download", headers={"Range": "bytes=100-", "If-Range": full.headers["etag"]})
    assert part.status_code == 206 and part.content == full.content[100:]
    stale = await phone.get("/music/1/download", headers={"Range": "bytes=100-", "If-Range": '"other"'})
    assert stale.status_code == 200


async def test_incremental_sync(ready, world, library_of_three):
    phone = library_of_three
    first = (await phone.get("/sync/updates?limit=2")).json()
    assert first["has_more"] and len(first["items"]) == 2
    rest = (await phone.get(f"/sync/updates?cursor={first['cursor']}")).json()
    assert not rest["has_more"] and len(rest["items"]) == 1
    cursor = rest["cursor"]
    assert (await phone.get(f"/sync/updates?cursor={cursor}")).json()["items"] == []

    assert (await phone.patch("/music/2/metadata", json={"title": "Yoz"})).json()["title"] == "Yoz"
    assert (await phone.delete("/music/1")).status_code == 204
    changes = (await phone.get(f"/sync/updates?cursor={cursor}")).json()["items"]
    assert [(m["id"], m["title"], m["deleted"]) for m in changes] == [(2, "Yoz", False), (1, "Дождь", True)]
    assert (await phone.get("/music/1/download")).status_code == 404


async def test_metadata_validation(library_of_three):
    phone = library_of_three
    for body in ({}, {"title": "  "}, {"path": "/etc/passwd"}, {"title": "x" * 600}):
        assert (await phone.patch("/music/1/metadata", json=body)).status_code == 422, body


async def test_acknowledgement_and_queue(ready, library_of_three):
    phone = library_of_three
    assert (await phone.get("/library/download-queue")).json()["total"] == 3
    sha = (await phone.get("/music/1")).json()["sha256"]
    body = {"items": [{"music_id": 1, "sha256": sha}, {"music_id": 2, "sha256": "0" * 64}]}
    for _ in range(2):  # repeating a confirmation is harmless
        assert (await phone.post("/device/acknowledge", json=body)).json() == {"acknowledged": [1], "rejected": [2]}
    assert (await phone.get("/library/download-queue")).json()["total"] == 2
    state = (await phone.post("/device/sync", json={"cursor": 3, "free_bytes": 5, "total_bytes": 10})).json()
    assert (state["downloaded_count"], state["pending_count"], state["free_bytes"]) == (1, 2, 5)
    assert (await phone.get("/sync/status")).json()["device_cursor"] == 3


async def test_retention_waits_for_every_confirmation(ready, library_of_three):
    phone, files = library_of_three, ready.settings.files_dir
    sha = (await phone.get("/music/1")).json()["sha256"]
    await phone.post("/device/acknowledge", json={"items": [{"music_id": 1, "sha256": sha}]})
    assert await library.apply_retention(ready.db, files, 1, 90) == 0  # too fresh
    async with ready.db.tx() as s:
        await s.execute(update(DeviceFile).values(acknowledged_at=utcnow() - timedelta(days=2)))
        s.add(Device(name="Second", token_hash="x"))
    assert await library.apply_retention(ready.db, files, 1, 90) == 0  # the second phone has nothing yet
    await devices.revoke(ready.db, 2)
    assert await library.apply_retention(ready.db, files, 1, 90) == 1
    assert sum(m.path is not None for m in await rows(ready)) == 2

    gone = await phone.get("/music/1/download")
    assert gone.status_code == 503 and gone.headers["retry-after"] == "30"
    await drain(ready)
    assert (await phone.get("/music/1/download")).status_code == 200


async def test_missing_file_is_noticed_at_start(ready, library_of_three, make_app):
    [first, *_] = await rows(ready)
    (ready.settings.files_dir / first.path).unlink()
    await ready.downloader.prepare()
    assert (await rows(ready))[0].download_status == "evicted"


async def test_rate_limit(app, http):
    codes = [(await http.post("/device/register", json={"code": "WRONGCODE1", "name": "x"})).status_code
             for _ in range(12)]
    assert codes.count(429) >= 1
    app.settings.rate_limit_per_minute = 1
    assert (await http.get("/health")).status_code == 429


async def test_no_telegram_secrets_reach_the_phone(ready, library_of_three):
    session = await ready.db.get_secret("session")
    for path in PROTECTED:
        body = (await library_of_three.get(path)).content
        assert session.encode() not in body and b"0" * 32 not in body and b"123456:TEST" not in body


async def test_status_endpoints(library_of_three):
    stats = (await library_of_three.get("/library/stats")).json()
    assert (stats["ready"], stats["artists"], stats["failed"]) == (3, 2, 0)
    assert stats["total_bytes"] == 3 * len(mp3(1))
    assert (await library_of_three.get("/system/status")).json()["telegram_connected"] is True
