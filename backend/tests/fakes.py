"""An in-memory Telegram: no test ever touches the network or a real account."""
import asyncio
import io
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

from aiohttp import web
from aiohttp.test_utils import TestServer
from mutagen.easyid3 import EasyID3
from telethon import errors
from telethon.tl.types import (
    Channel, Document, DocumentAttributeAudio, DocumentAttributeFilename, DocumentAttributeVideo, User,
)

CHANNEL = 1234567
LINK = "https://t.me/musiqam"
START = datetime(2024, 1, 1, tzinfo=timezone.utc)


def mp3(seed: int = 0, frames: int = 40, **tags) -> bytes:
    """A valid silent MP3; `seed` makes the content unique."""
    frame = b"\xff\xfb\x90\x00" + bytes(413)
    data = io.BytesIO(frame * frames + b"\xff\xfb\x90\x00" + seed.to_bytes(4, "big") + bytes(409))
    if tags:
        id3 = EasyID3()
        id3.update({k: [v] for k, v in tags.items()})
        id3.save(data)
    return data.getvalue()


def channel(id: int, title: str) -> Channel:
    return Channel(id=id, title=title, photo=None, date=START, access_hash=77)


class World:
    """What exists on the Telegram side, shared by every client."""

    def __init__(self):
        self.messages: dict[int, SimpleNamespace] = {}
        self.files: dict[int, bytes] = {}
        self.password: str | None = None
        self.sessions: set[str] = set()
        self.offsets: list[int] = []
        self.scans: list[int] = []
        self.break_after: int | None = None  # drop the connection once after this many bytes
        self.scan_error_at: int | None = None
        self.flood = 0
        self.online = True
        self.next_doc = 1000

    def add(self, filename="", mime="audio/mpeg", data=None, audio=True, title=None, performer=None,
            voice=False, video=False, message_id=None):
        mid = message_id or max(self.messages, default=0) + 1
        data = mp3(mid) if data is None else data
        attrs = [DocumentAttributeFilename(filename)] if filename else []
        if audio:
            attrs.append(DocumentAttributeAudio(duration=60, voice=voice, title=title, performer=performer))
        if video:
            attrs.append(DocumentAttributeVideo(duration=1, w=1, h=1))
        self.next_doc += 1
        doc = Document(self.next_doc, 1, b"", START, mime, len(data), 1, attrs)
        self.files[doc.id] = data
        self.messages[mid] = SimpleNamespace(
            id=mid, date=START + timedelta(minutes=mid), document=doc, media=SimpleNamespace(document=doc))
        return self.messages[mid]

    def add_text(self):
        mid = max(self.messages, default=0) + 1
        self.messages[mid] = SimpleNamespace(id=mid, date=START, document=None, media=None)


class FakeClient:
    def __init__(self, world: World, session: str, api_id: int, api_hash: str):
        self.world, self.api_id, self.token = world, api_id, session
        self.session = SimpleNamespace(save=lambda: self.token)
        self.online, self.handlers = False, {}

    async def connect(self):
        if not self.world.online:
            raise ConnectionError("offline")
        self.online = True

    async def disconnect(self):
        self.online = False

    def is_connected(self):
        return self.online

    async def is_user_authorized(self):
        return self.token in self.world.sessions

    async def send_code_request(self, phone):
        if self.api_id == 99999:
            raise errors.ApiIdInvalidError(None)
        return SimpleNamespace(phone_code_hash="hash")

    async def sign_in(self, phone=None, code=None, *, password=None, phone_code_hash=None):
        if password is not None:
            if password != self.world.password:
                raise errors.PasswordHashInvalidError(None)
        elif code != "12345":
            raise errors.PhoneCodeInvalidError(None)
        elif self.world.password:
            raise errors.SessionPasswordNeededError(None)
        self._authorize()

    def _authorize(self):
        self.token = f"session-{len(self.world.sessions)}"
        self.world.sessions.add(self.token)

    async def qr_login(self):
        client = self

        class QR:
            url, waits = "tg://login?token=one", 0

            async def wait(self):
                self.waits += 1
                if self.waits == 1:
                    raise asyncio.TimeoutError
                client._authorize()

            async def recreate(self):
                self.url = "tg://login?token=two"

        return QR()

    async def get_me(self):
        return SimpleNamespace(id=42, first_name="Test", last_name=None)

    async def log_out(self):
        self.world.sessions.discard(self.token)
        self.online = False

    def add_event_handler(self, callback, event):
        self.handlers[type(event).__qualname__.split(".")[0]] = callback

    async def iter_dialogs(self):
        yield SimpleNamespace(is_channel=False, name="Do'stim", entity=SimpleNamespace(id=5))
        yield SimpleNamespace(is_channel=True, name="Musiqam", entity=channel(CHANNEL, "Musiqam"))

    async def get_entity(self, link):
        found = {"@musiqam": channel(CHANNEL, "Musiqam"), "https://t.me/+Ab-c_1": channel(CHANNEL, "Musiqam"),
                 "@boshqa": channel(999, "Boshqa"), "@dostim": User(id=5)}
        if link not in found:
            raise ValueError("no such entity")
        return found[link]

    async def iter_messages(self, peer, reverse, min_id):
        assert reverse and peer.channel_id == CHANNEL and peer.access_hash == 77
        self.world.scans.append(min_id)
        for mid in sorted(self.world.messages):
            if mid <= min_id:
                continue
            if mid == self.world.scan_error_at:
                self.world.scan_error_at = None
                raise ConnectionError("dropped")
            yield self.world.messages[mid]

    async def get_messages(self, peer, ids=None, limit=None):
        if self.world.flood:
            seconds, self.world.flood = self.world.flood, 0
            raise errors.FloodWaitError(None, seconds)
        return self.world.messages.get(ids)

    async def iter_download(self, media, offset=0, request_size=0):
        self.world.offsets.append(offset)
        data = self.world.files[media.document.id]
        for start in range(offset, len(data), request_size):
            if self.world.break_after is not None and start >= self.world.break_after:
                self.world.break_after = None
                raise ConnectionError("dropped")
            yield data[start:start + request_size]


@asynccontextmanager
async def lyrics_services():
    """LRCLIB, Groq and ElevenLabs on localhost. Yields the address and a dict that records and steers them."""
    state = {"calls": [], "fail": None}

    async def search(request):
        state["calls"].append(dict(request.query))
        name, artist = request.query["track_name"], request.query["artist_name"]
        return web.json_response([
            {"trackName": name, "artistName": artist, "duration": 200.0, "syncedLyrics": "[00:01.00] boshqa"},
            {"trackName": name, "artistName": artist, "duration": 60.0, "syncedLyrics": f"[00:01.00] {name}"},
        ] if name.startswith("song") else [])

    async def listen(request):
        form = await request.post()
        fields = {k: v for k, v in form.items() if k != "file"}
        state["calls"].append({**fields, "bytes": len(form["file"].file.read())})
        key = request.headers.get("xi-api-key") or request.headers["Authorization"].removeprefix("Bearer ")
        if state["fail"]:
            code, body = state["fail"]
            return web.json_response(body, status=code, headers={"Retry-After": "7"})
        if key.startswith("gsk_"):
            return web.json_response({"language": "uzbek", "segments": [
                {"start": 1.5, "text": " Bahor keldi", "no_speech_prob": 0.1}, {"start": 9, "text": " Thanks!", "no_speech_prob": 0.9}]})
        # The shape of a real Scribe v3 answer.
        return web.json_response({"language_code": "jpn", "words": [
            {"text": t, "start": s, "end": e, "type": "word"} for t, s, e in
            [("春", .14, .32), ("が", .34, .48), ("来た", .48, .76), ("。", .76, .76), ("花", .9, 1.1), ("が", 3, 3.2)]]})

    app = web.Application(client_max_size=50 * 1024**2)
    app.add_routes([web.get("/api/search", search), web.post("/openai/v1/audio/transcriptions", listen),
                    web.post("/v1/speech-to-text", listen)])
    async with TestServer(app) as server:
        yield str(server.make_url("")).rstrip("/"), state
