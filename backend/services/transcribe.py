"""Where song texts come from: the free LRCLIB database, then speech recognition with the owner's own key."""
import re
from pathlib import Path

import aiohttp

LRCLIB = "https://lrclib.net"
GROQ = "https://api.groq.com"
ELEVENLABS = "https://api.elevenlabs.io"
# LRCLIB asks every client to name itself.
AGENT = {"User-Agent": "MyMusicApp/1.0"}
GROQ_MAX_BYTES = 25 * 1024**2
GAP, WIDTH = 0.8, 42


class KeyRejected(Exception):
    """The key is wrong or its quota is used up; no other song will do better."""


class Busy(Exception):
    def __init__(self, seconds: float):
        self.seconds = seconds


class TooBig(Exception):
    pass


def provider(key: str) -> str | None:
    return "groq" if key.startswith("gsk_") else "elevenlabs" if key.startswith("sk_") else None


def session() -> aiohttp.ClientSession:
    return aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=600, sock_connect=20), trust_env=True)


def plain(text: str) -> str:
    """'Song (Official Video) | @channel' -> 'song': only what identifies the song."""
    text = re.sub(r"[(\[{].*?[)\]}]|@\w+|(https?://|t\.me/|www\.)\S+", " ", text.casefold())
    return " ".join(re.findall(r"\w+", text))


async def find(http: aiohttp.ClientSession, title: str, artist: str, duration: float) -> dict | None:
    """Synced lyrics of exactly this recording, or None. A wrong text is worse than no text."""
    name, singer = plain(title), plain(artist)
    if not name or not singer:
        return None
    async with http.get(f"{LRCLIB}/api/search", params={"track_name": name, "artist_name": singer}, headers=AGENT) as r:
        if r.status == 429:
            raise Busy(_seconds(r))
        r.raise_for_status()
        found = await r.json()
    for item in sorted(found, key=lambda i: abs((i.get("duration") or 0) - duration)):
        other = plain(item.get("artistName") or "")
        if (item.get("syncedLyrics") and abs((item.get("duration") or 0) - duration) <= 3
                and plain(item.get("trackName") or "") == name and other and (other in singer or singer in other)):
            return {"source": "lrclib", "language": "", "text": item["syncedLyrics"]}
    return None


async def transcribe(http: aiohttp.ClientSession, key: str, path: Path, mime: str) -> dict:
    """Listens to the file; the language is detected, never translated. Empty text means nobody sings."""
    if provider(key) == "groq":
        return await _groq(http, key, path, mime)
    return await _elevenlabs(http, key, path, mime)


async def _post(http, url: str, headers: dict, fields: list, path: Path, mime: str) -> dict:
    with open(path, "rb") as f:
        form = aiohttp.FormData(fields)
        form.add_field("file", f, filename=path.name, content_type=mime)
        async with http.post(url, headers=headers, data=form) as r:
            if r.status == 429:
                raise Busy(_seconds(r))
            if r.status == 413:
                raise TooBig("fayl juda katta")
            if r.status >= 400:
                detail = (await r.text())[:300]
                if r.status in (401, 402, 403) or "quota" in detail:
                    raise KeyRejected(detail)
                raise ValueError(f"{r.status}: {detail}")
            return await r.json()


async def _groq(http, key: str, path: Path, mime: str) -> dict:
    if path.stat().st_size > GROQ_MAX_BYTES:
        raise TooBig("Groq 25 MB dan katta faylni qabul qilmaydi")
    data = await _post(http, f"{GROQ}/openai/v1/audio/transcriptions", {"Authorization": f"Bearer {key}"},
                       [("model", "whisper-large-v3"), ("response_format", "verbose_json")], path, mime)
    # Whisper invents words over instrumental parts and marks them itself.
    lines = [(s["start"], s["text"]) for s in data.get("segments") or [] if s.get("no_speech_prob", 0) < 0.6]
    return {"source": "groq", "language": data.get("language") or "", "text": lrc(lines)}


async def _elevenlabs(http, key: str, path: Path, mime: str) -> dict:
    data = await _post(http, f"{ELEVENLABS}/v1/speech-to-text", {"xi-api-key": key},
                       [("model_id", "scribe_v3"), ("timestamps_granularity", "word"), ("tag_audio_events", "false")],
                       path, mime)
    return {"source": "elevenlabs", "language": data.get("language_code") or "", "text": lrc(join(data.get("words") or []))}


def join(words: list[dict]) -> list[tuple[float, str]]:
    """Words into lines: a new one after a pause, a full stop or when it gets too long to read."""
    lines, start, text, end = [], 0.0, "", 0.0
    for word in words:
        if word["type"] == "audio_event":
            continue
        if word["type"] == "word":
            if text and (word["start"] - end > GAP or width(text) >= WIDTH or re.search(r"[.!?…。！？]\s*$", text)):
                # A lone "。" belongs to the line before it.
                if re.search(r"\w", word["text"]):
                    lines.append((start, text))
                    text = ""
            if not text:
                start = word["start"]
            end = word["end"]
        text += word["text"]
    return lines + [(start, text)] if text.strip() else lines


def width(text: str) -> int:
    return sum(2 if "\u3000" <= c <= "\uffef" else 1 for c in text)


def lrc(lines: list[tuple[float, str]]) -> str:
    return "\n".join(f"[{int(t // 60):02}:{t % 60:05.2f}]{' '.join(text.split())}" for t, text in lines if text.strip())


def _seconds(response) -> float:
    try:
        return max(5.0, float(response.headers.get("Retry-After", "60")))
    except ValueError:
        return 60.0
