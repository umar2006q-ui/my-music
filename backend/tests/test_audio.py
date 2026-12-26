import pytest

from backend.services.metadata import parse_filename, read_tags
from backend.telegram.audio import detect_audio
from backend.tests.fakes import World, mp3


@pytest.mark.parametrize("name,mime,fmt", [
    ("a.mp3", "audio/mpeg", "mp3"), ("a.m4a", "audio/mp4", "m4a"), ("a.aac", "audio/aac", "aac"),
    ("a.flac", "audio/flac", "flac"), ("a.wav", "audio/x-wav", "wav"), ("a.ogg", "audio/ogg", "ogg"),
    ("a.opus", "audio/ogg", "opus"), ("", "audio/mpeg", "mp3"), ("A.MP3", "application/octet-stream", "mp3"),
])
def test_supported_formats_as_music_and_as_document(name, mime, fmt):
    for as_audio in (True, False):
        assert detect_audio(World().add(name, mime, audio=as_audio)).format == fmt


@pytest.mark.parametrize("name,mime,extra", [
    ("a.pdf", "application/pdf", {}), ("a.jpg", "image/jpeg", {}), ("a.webp", "image/webp", {}),
    ("a.mp4", "video/mp4", {"video": True}), ("a.zip", "application/zip", {}), ("a.amr", "audio/amr", {}),
    ("a.mp3", "video/mp4", {"video": True}),
])
def test_everything_else_is_ignored(name, mime, extra):
    assert detect_audio(World().add(name, mime, audio=False, **extra)) is None


def test_text_and_voice():
    world = World()
    world.add_text()
    assert detect_audio(world.messages[1]) is None
    voice = world.add("", "audio/ogg", voice=True)
    assert detect_audio(voice) is None
    assert detect_audio(voice, include_voice=True).title == f"Ovozli xabar {voice.id}"


@pytest.mark.parametrize("name,expected", [
    ("Artist - Title.mp3", ("Artist", "Title")), ("01. Artist - Title.mp3", ("Artist", "Title")),
    ("03 - Artist - Title.flac", ("Artist", "Title")), ("Yolg'iz_qo'shiq.mp3", ("", "Yolg'iz qo'shiq")),
    ("50 Cent - In Da Club.mp3", ("50 Cent", "In Da Club")), ("7 Rings.mp3", ("", "7 Rings")), ("", ("", "")),
])
def test_filename_parsing(name, expected):
    assert parse_filename(name) == expected


def test_embedded_tags(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(mp3(title="Qo'shiq", artist="Ijrochi", album="Albom"))
    tags = read_tags(path)
    assert (tags["title"], tags["artist"], tags["album"]) == ("Qo'shiq", "Ijrochi", "Albom")
    assert tags["duration"] > 0.5
    path.write_bytes(b"not audio at all")
    assert read_tags(path) == {}
