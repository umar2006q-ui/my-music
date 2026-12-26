from dataclasses import dataclass
from datetime import datetime

from telethon.tl.types import DocumentAttributeAudio, DocumentAttributeFilename, DocumentAttributeVideo

from backend.services.metadata import parse_filename

MIME_TO_FORMAT = {
    "audio/mpeg": "mp3", "audio/mp3": "mp3", "audio/mpeg3": "mp3", "audio/x-mpeg-3": "mp3",
    "audio/mp4": "m4a", "audio/m4a": "m4a", "audio/x-m4a": "m4a",
    "audio/aac": "aac", "audio/x-aac": "aac", "audio/aacp": "aac",
    "audio/flac": "flac", "audio/x-flac": "flac",
    "audio/wav": "wav", "audio/x-wav": "wav", "audio/wave": "wav", "audio/vnd.wave": "wav",
    "audio/ogg": "ogg", "application/ogg": "ogg", "audio/vorbis": "ogg", "audio/opus": "opus",
}
FORMATS = set(MIME_TO_FORMAT.values())


@dataclass
class AudioInfo:
    message_id: int
    document_id: int
    filename: str
    title: str
    artist: str
    duration: float
    format: str
    mime_type: str
    file_size: int
    published_at: datetime


def detect_audio(message, include_voice: bool = False) -> AudioInfo | None:
    """Returns the audio in a Telegram message, whether sent as music or as a plain document."""
    doc = getattr(message, "document", None)
    if doc is None:
        return None
    audio, filename = None, ""
    for attr in doc.attributes:
        if isinstance(attr, DocumentAttributeVideo):
            return None
        if isinstance(attr, DocumentAttributeAudio):
            audio = attr
        elif isinstance(attr, DocumentAttributeFilename):
            filename = attr.file_name or ""
    if audio and audio.voice and not include_voice:
        return None

    mime = (doc.mime_type or "").lower()
    ext = filename.rsplit(".", 1)[-1].lower() if "." in filename else ""
    if ext and ext not in FORMATS and not mime.startswith("audio/"):
        return None
    fmt = ext if ext in FORMATS else MIME_TO_FORMAT.get(mime)
    if fmt is None:
        return None

    artist, title = parse_filename(filename)
    if audio:
        artist, title = audio.performer or artist, audio.title or title
    if audio and audio.voice:
        title = title or f"Ovozli xabar {message.id}"
    return AudioInfo(
        message_id=message.id,
        document_id=doc.id,
        filename=(filename or f"{message.id}.{fmt}")[:512],
        title=(title or f"Audio {message.id}")[:512],
        artist=artist[:512],
        duration=float(audio.duration) if audio else 0.0,
        format=fmt,
        mime_type=(mime or "application/octet-stream")[:128],
        file_size=doc.size,
        published_at=message.date,
    )
