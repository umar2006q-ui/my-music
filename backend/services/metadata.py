import logging
import re
from pathlib import Path

import mutagen

log = logging.getLogger(__name__)


def parse_filename(filename: str) -> tuple[str, str]:
    """'01. Artist - Title.mp3' -> ('Artist', 'Title')"""
    stem = re.sub(r"\.\w{2,4}$", "", filename).replace("_", " ").strip()
    stem = re.sub(r"^\d{1,3}(\s*[.)]\s*|\s+-\s+)", "", stem)
    artist, sep, title = stem.partition(" - ")
    return (artist.strip(), title.strip()) if sep and title.strip() else ("", stem)


def read_tags(path: Path) -> dict:
    """Embedded tags; only the keys that have a value. Unreadable tags are not an error: the audio may still play."""
    try:
        audio = mutagen.File(path, easy=True)
    except Exception as e:
        log.warning("cannot read tags of %s: %s", path.name, e)
        return {}
    if audio is None:
        return {}
    result = {}
    for key in ("title", "artist", "album"):
        try:
            value = ((audio.tags or {}).get(key) or [""])[0]
        except (ValueError, KeyError):
            continue  # raw ID3 inside WAV/AAC has no easy keys
        if value := str(value).replace("\x00", "").strip():
            result[key] = value[:512]
    if length := getattr(audio.info, "length", 0):
        result["duration"] = float(length)
    return result
