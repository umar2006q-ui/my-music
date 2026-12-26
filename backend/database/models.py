from datetime import datetime, timezone

from sqlalchemy import BigInteger, Boolean, DateTime, Float, ForeignKey, Index, Integer, String, Text, TypeDecorator
from sqlalchemy import UniqueConstraint, text
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


class UtcDateTime(TypeDecorator):
    """SQLite drops the time zone; put UTC back on read."""

    impl = DateTime(timezone=True)
    cache_ok = True

    def process_result_value(self, value, dialect):
        return value.replace(tzinfo=timezone.utc) if value and value.tzinfo is None else value


class Base(DeclarativeBase):
    type_annotation_map = {datetime: UtcDateTime}


class Setting(Base):
    __tablename__ = "settings"
    key: Mapped[str] = mapped_column(String(64), primary_key=True)
    value: Mapped[str] = mapped_column(Text)


class Counter(Base):
    __tablename__ = "counters"
    name: Mapped[str] = mapped_column(String(32), primary_key=True)
    value: Mapped[int] = mapped_column(BigInteger, default=0)


class Channel(Base):
    """A source channel and its persistent import cursor."""

    __tablename__ = "channels"
    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=False)
    access_hash: Mapped[int] = mapped_column(BigInteger)
    title: Mapped[str] = mapped_column(String(512))
    # idle | running | paused | completed
    status: Mapped[str] = mapped_column(String(16), default="idle")
    last_message_id: Mapped[int] = mapped_column(BigInteger, default=0)
    scanned: Mapped[int] = mapped_column(Integer, default=0)
    last_sync_at: Mapped[datetime | None]


class Music(Base):
    """One audio file of one Telegram message. The rows with download_status='pending' are the work queue."""

    __tablename__ = "music"
    __table_args__ = (
        UniqueConstraint("channel_id", "message_id", "document_id", name="uq_music_source"),
        Index(
            "uq_music_ready_sha256", "sha256", unique=True,
            sqlite_where=text("processing_status = 'ready'"),
            postgresql_where=text("processing_status = 'ready'"),
        ),
        Index("ix_music_queue", "download_status", "next_attempt_at"),
        Index("ix_music_status_published", "processing_status", "published_at"),
        Index("ix_music_artist", "artist"),
        Index("ix_music_album", "album"),
    )
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    channel_id: Mapped[int] = mapped_column(BigInteger)
    message_id: Mapped[int] = mapped_column(BigInteger)
    document_id: Mapped[int] = mapped_column(BigInteger)
    filename: Mapped[str] = mapped_column(String(512))
    title: Mapped[str] = mapped_column(String(512))
    artist: Mapped[str] = mapped_column(String(512), default="")
    album: Mapped[str] = mapped_column(String(512), default="")
    duration: Mapped[float] = mapped_column(Float, default=0)
    format: Mapped[str] = mapped_column(String(8))
    mime_type: Mapped[str] = mapped_column(String(128))
    file_size: Mapped[int] = mapped_column(BigInteger)
    sha256: Mapped[str | None] = mapped_column(String(64))
    published_at: Mapped[datetime]
    # queued | ready | duplicate | failed | deleted
    processing_status: Mapped[str] = mapped_column(String(16), default="queued")
    # pending | downloading | done | failed | evicted | none
    download_status: Mapped[str] = mapped_column(String(16), default="pending")
    path: Mapped[str | None] = mapped_column(String(256))
    live: Mapped[bool] = mapped_column(Boolean, default=False)
    metadata_edited: Mapped[bool] = mapped_column(Boolean, default=False)
    # Case-folded in Python: SQLite LIKE ignores case for ASCII only.
    search_text: Mapped[str] = mapped_column(Text, default="")
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    next_attempt_at: Mapped[datetime] = mapped_column(default=utcnow)
    error: Mapped[str | None] = mapped_column(Text)
    # Position in the change feed; 0 while the row was never visible to devices.
    revision: Mapped[int] = mapped_column(BigInteger, default=0, index=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    synced_at: Mapped[datetime | None]
    # Grows whenever the song's text changes; 0 means it has none.
    lyrics_version: Mapped[int] = mapped_column(Integer, default=0, server_default="0")

    def refresh_search(self) -> None:
        self.search_text = " ".join([self.title, self.artist, self.album, self.filename]).casefold()


class Lyrics(Base):
    """The synced text (LRC) of one song. A song without a row was not looked at yet."""

    __tablename__ = "lyrics"
    music_id: Mapped[int] = mapped_column(ForeignKey("music.id", ondelete="CASCADE"), primary_key=True)
    # pending | missing | done | none | failed
    status: Mapped[str] = mapped_column(String(16), default="pending")
    source: Mapped[str] = mapped_column(String(16), default="")
    language: Mapped[str] = mapped_column(String(32), default="")
    text: Mapped[str] = mapped_column(Text, default="")
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    next_attempt_at: Mapped[datetime] = mapped_column(default=utcnow)
    error: Mapped[str | None] = mapped_column(Text)


class Device(Base):
    __tablename__ = "devices"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(128))
    token_hash: Mapped[str] = mapped_column(String(64), unique=True)
    revoked: Mapped[bool] = mapped_column(Boolean, default=False)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    last_seen_at: Mapped[datetime] = mapped_column(default=utcnow)
    last_sync_at: Mapped[datetime | None]
    cursor: Mapped[int] = mapped_column(BigInteger, default=0)
    free_bytes: Mapped[int] = mapped_column(BigInteger, default=0)
    total_bytes: Mapped[int] = mapped_column(BigInteger, default=0)
    paused_low_storage: Mapped[bool] = mapped_column(Boolean, default=False)


class DeviceFile(Base):
    """A device's confirmation that it holds a verified copy."""

    __tablename__ = "device_files"
    device_id: Mapped[int] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"), primary_key=True)
    music_id: Mapped[int] = mapped_column(ForeignKey("music.id", ondelete="CASCADE"), primary_key=True, index=True)
    acknowledged_at: Mapped[datetime] = mapped_column(default=utcnow)


class ErrorLog(Base):
    __tablename__ = "error_logs"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    source: Mapped[str] = mapped_column(String(64))
    message: Mapped[str] = mapped_column(Text)
