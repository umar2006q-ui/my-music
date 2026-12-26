from datetime import datetime
from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, computed_field

Text = Annotated[str, StringConstraints(strip_whitespace=True, max_length=512)]


class MusicOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: int
    title: str
    artist: str
    album: str
    duration: float
    format: str
    mime_type: str
    file_size: int
    sha256: str
    filename: str
    published_at: datetime
    revision: int
    lyrics_version: int
    processing_status: str = Field(exclude=True)

    @computed_field
    @property
    def deleted(self) -> bool:
        return self.processing_status == "deleted"


class MusicPage(BaseModel):
    items: list[MusicOut]
    total: int
    limit: int
    offset: int


class MetadataOut(MusicOut):
    channel_id: int
    message_id: int
    metadata_edited: bool
    download_status: str
    created_at: datetime
    synced_at: datetime | None


class MetadataPatch(BaseModel):
    model_config = ConfigDict(extra="forbid")
    title: Annotated[Text, StringConstraints(min_length=1)] | None = None
    artist: Text | None = None
    album: Text | None = None


class Updates(BaseModel):
    epoch: str
    cursor: int
    has_more: bool
    items: list[MusicOut]


class LyricsOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    source: str
    language: str
    text: str


Sha = Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{64}$")]


class PlaylistBackup(BaseModel):
    name: str = Field(max_length=200)
    tracks: list[Sha] = Field(max_length=50_000)


class Backup(BaseModel):
    favorites: list[Sha] = Field(max_length=50_000)
    playlists: list[PlaylistBackup] = Field(max_length=1000)


class RegisterIn(BaseModel):
    code: str = Field(min_length=6, max_length=32)
    name: str = Field(min_length=1, max_length=128)


class RegisterOut(BaseModel):
    device_id: int
    token: str


class SyncIn(BaseModel):
    cursor: int = Field(ge=0)
    free_bytes: int = Field(ge=0)
    total_bytes: int = Field(ge=0)
    paused_low_storage: bool = False


class Ack(BaseModel):
    music_id: int
    sha256: str = Field(pattern=r"^[0-9a-f]{64}$")


class AckIn(BaseModel):
    items: list[Ack] = Field(max_length=500)


class AckOut(BaseModel):
    acknowledged: list[int]
    rejected: list[int]


class DeviceStorage(BaseModel):
    free_bytes: int
    total_bytes: int
    paused_low_storage: bool
    last_sync_at: datetime | None
    downloaded_count: int
    downloaded_bytes: int
    pending_count: int
    pending_bytes: int
