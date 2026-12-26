import json
import logging
import shutil
import time
from collections import Counter
from typing import Annotated

from fastapi import Depends, FastAPI, HTTPException, Query, Request
from fastapi.responses import FileResponse, JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select, text

from backend.api import schemas as sc
from backend.database.db import current_revision
from backend.database.models import Device, DeviceFile, Lyrics, Music, Setting, utcnow
from backend.services import devices, library

log = logging.getLogger("backend.api")
bearer = HTTPBearer(auto_error=False)
Limit = Annotated[int, Query(ge=1, le=200)]
Offset = Annotated[int, Query(ge=0)]
REGISTER_PER_MINUTE = 10


class RateLimiter:
    """Fixed one-minute windows per client address."""

    # shortcut: counters live in this process, move them to a shared store if the API gets several workers.
    def __init__(self):
        self.window, self.hits = 0, Counter()

    def allow(self, key: str, limit: int) -> bool:
        window = int(time.time() // 60)
        if window != self.window:
            self.window, self.hits = window, Counter()
        self.hits[key] += 1
        return self.hits[key] <= limit


def create_api(app) -> FastAPI:
    """`app` is the backend.app.App that owns the database, collector and downloader."""
    api = FastAPI(title="MY MUSIC", version="1.0", docs_url=None, redoc_url=None, openapi_url=None)
    limiter = RateLimiter()
    db, settings = app.db, app.settings

    @api.middleware("http")
    async def guard(request: Request, call_next):
        started = time.monotonic()
        host = request.client.host if request.client else "?"
        allowed = limiter.allow(host, settings.rate_limit_per_minute)
        if allowed and request.url.path == "/api/v1/device/register":
            allowed = limiter.allow(f"register:{host}", REGISTER_PER_MINUTE)
        if allowed:
            response = await call_next(request)
        else:
            response = JSONResponse({"detail": "Too many requests"}, 429, headers={"Retry-After": "60"})
        log.info("%s %s %s %.0fms", request.method, request.url.path, response.status_code,
                 (time.monotonic() - started) * 1000)
        return response

    @api.exception_handler(Exception)
    async def crashed(request: Request, error: Exception):
        await db.log_error("api", error)
        return JSONResponse({"detail": "Internal server error"}, 500)

    async def current_device(auth: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)]) -> Device:
        device = await devices.authenticate(db, auth.credentials, settings.token_idle_days) if auth else None
        if device is None:
            raise HTTPException(401, "Invalid or expired token", {"WWW-Authenticate": "Bearer"})
        return device

    Auth = Annotated[Device, Depends(current_device)]

    async def ready_music(music_id: int, _: Auth) -> Music:
        music = await library.get_ready(db, music_id)
        if music is None:
            raise HTTPException(404, "Music not found")
        return music

    Ready = Annotated[Music, Depends(ready_music)]

    async def listing(stmt, limit: int, offset: int) -> dict:
        items, total = await library.page(db, stmt, limit, offset)
        return {"items": items, "total": total, "limit": limit, "offset": offset}

    @api.get("/api/v1/health")
    async def health():
        async with db.read() as s:
            await s.execute(text("SELECT 1"))
        return {"status": "ok"}

    @api.post("/api/v1/device/register", response_model=sc.RegisterOut, status_code=201)
    async def register(body: sc.RegisterIn):
        result = await devices.register(db, body.code, body.name)
        if result is None:
            raise HTTPException(403, "Invalid or expired pairing code")
        device, token = result
        await app.notify(f"📱 Yangi qurilma ulandi: {device.name}")
        return {"device_id": device.id, "token": token}

    @api.get("/api/v1/music", response_model=sc.MusicPage)
    async def list_music(_: Auth, limit: Limit = 50, offset: Offset = 0, artist: str | None = None,
                         album: str | None = None, format: str | None = None):
        return await listing(library.matching(artist=artist, album=album, format=format), limit, offset)

    @api.get("/api/v1/music/search", response_model=sc.MusicPage)
    async def search(_: Auth, q: Annotated[str, Query(min_length=1, max_length=200)],
                     limit: Limit = 50, offset: Offset = 0):
        return await listing(library.matching(q), limit, offset)

    @api.get("/api/v1/music/recent", response_model=sc.MusicPage)
    async def recent(_: Auth, limit: Limit = 50):
        return await listing(library.matching(), limit, 0)

    @api.get("/api/v1/music/{music_id}", response_model=sc.MusicOut)
    async def get_music(music: Ready):
        return music

    @api.get("/api/v1/music/{music_id}/metadata", response_model=sc.MetadataOut)
    async def get_metadata(music: Ready):
        return music

    @api.patch("/api/v1/music/{music_id}/metadata", response_model=sc.MetadataOut)
    async def patch_metadata(music: Ready, body: sc.MetadataPatch):
        values = body.model_dump(exclude_none=True)
        if not values:
            raise HTTPException(422, "Nothing to change")
        if (updated := await library.edit(db, music.id, values)) is None:
            raise HTTPException(404, "Music not found")
        return updated

    @api.delete("/api/v1/music/{music_id}", status_code=204)
    async def delete_music(music: Ready):
        await library.remove(db, settings.files_dir, music.id)

    @api.get("/api/v1/music/{music_id}/download")
    async def download(music: Ready):
        path = settings.files_dir / music.path if music.path else None
        if path is None or not path.is_file():
            await library.request_file(db, music.id)
            app.downloader.wake.set()
            raise HTTPException(503, "File is being fetched again", {"Retry-After": "30"})
        # FileResponse answers Range requests, so interrupted downloads resume.
        return FileResponse(path, media_type=music.mime_type, filename=music.filename,
                            headers={"ETag": f'"{music.sha256}"', "X-Content-SHA256": music.sha256})

    @api.get("/api/v1/music/{music_id}/lyrics", response_model=sc.LyricsOut)
    async def get_lyrics(music: Ready):
        async with db.read() as s:
            row = await s.get(Lyrics, music.id)
        if row is None or not row.text:
            raise HTTPException(404, "No lyrics")
        return row

    @api.post("/api/v1/music/{music_id}/lyrics", status_code=202)
    async def redo_lyrics(music: Ready):
        if not await app.lyrics.again(music.id):
            raise HTTPException(409, "No speech recognition key")

    @api.put("/api/v1/device/backup", status_code=204)
    async def save_backup(device: Auth, body: sc.Backup):
        """Favourites and playlists live on the phone only; this copy survives the phone."""
        await db.set(f"phone:{device.id}", json.dumps({"saved_at": utcnow().timestamp(), "data": body.model_dump()}))

    @api.get("/api/v1/device/backup", response_model=sc.Backup)
    async def get_backup(device: Auth):
        """The newest copy, another phone's first: a new phone asks before it has anything of its own."""
        async with db.read() as s:
            rows = list(await s.scalars(select(Setting).where(Setting.key.startswith("phone:"))))
        if not rows:
            raise HTTPException(404, "No backup")
        own = f"phone:{device.id}"
        return max(((row.key != own, json.loads(row.value)) for row in rows), key=lambda r: (r[0], r[1]["saved_at"]))[1]["data"]

    @api.get("/api/v1/sync/status")
    async def sync_status(device: Auth):
        channel = await app.tg.selected_channel()
        async with db.read() as s:
            revision = await current_revision(s)
        return {
            "epoch": await db.get("epoch"),
            "revision": revision,
            "device_cursor": device.cursor,
            "telegram_connected": app.tg.connected,
            "import_status": channel.status if channel else "no_channel",
            "last_sync_at": channel.last_sync_at if channel else None,
        }

    @api.get("/api/v1/sync/updates", response_model=sc.Updates)
    async def sync_updates(_: Auth, cursor: Offset = 0, limit: Limit = 200):
        """Everything that changed after `cursor`. A different epoch means: start again from 0."""
        async with db.read() as s:
            rows = list(await s.scalars(
                select(Music).where(Music.revision > cursor).order_by(Music.revision).limit(limit + 1)))
        items = rows[:limit]
        return {
            "epoch": await db.get("epoch"),
            "cursor": items[-1].revision if items else cursor,
            "has_more": len(rows) > limit,
            "items": items,
        }

    @api.post("/api/v1/device/sync", response_model=sc.DeviceStorage)
    async def device_sync(device: Auth, body: sc.SyncIn):
        async with db.tx() as s:
            row = await s.get(Device, device.id)
            for key, value in body.model_dump().items():
                setattr(row, key, value)
            row.last_sync_at = utcnow()
        return await device_storage(row)

    @api.post("/api/v1/device/acknowledge", response_model=sc.AckOut)
    async def acknowledge(device: Auth, body: sc.AckIn):
        wanted = {item.music_id: item.sha256 for item in body.items}
        async with db.tx() as s:
            hashes = dict((await s.execute(select(Music.id, Music.sha256).where(Music.id.in_(wanted)))).tuples().all())
            known = set(await s.scalars(select(DeviceFile.music_id).where(
                DeviceFile.device_id == device.id, DeviceFile.music_id.in_(wanted))))
            good = [i for i, sha in wanted.items() if hashes.get(i) == sha]
            s.add_all(DeviceFile(device_id=device.id, music_id=i) for i in good if i not in known)
        return {"acknowledged": good, "rejected": [i for i in wanted if i not in good]}

    @api.get("/api/v1/device/storage", response_model=sc.DeviceStorage)
    async def device_storage(device: Auth):
        async with db.read() as s:
            progress = await library.device_progress(s, device.id)
        return {
            "free_bytes": device.free_bytes, "total_bytes": device.total_bytes,
            "paused_low_storage": device.paused_low_storage, "last_sync_at": device.last_sync_at, **progress,
        }

    @api.get("/api/v1/library/stats")
    async def library_stats(_: Auth):
        return await library.stats(db)

    @api.get("/api/v1/library/download-queue", response_model=sc.MusicPage)
    async def download_queue(device: Auth, limit: Limit = 50, offset: Offset = 0):
        return await listing(library.unacknowledged(device.id), limit, offset)

    @api.get("/api/v1/system/status")
    async def system_status(_: Auth):
        disk = shutil.disk_usage(settings.data_dir)
        return {
            "uptime_seconds": app.uptime,
            "telegram_connected": app.tg.connected,
            "workers": app.worker_health(),
            "disk_free_bytes": disk.free,
            "disk_total_bytes": disk.total,
        }

    return api
