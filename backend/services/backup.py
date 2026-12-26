"""Database backup and restore for SQLite. PostgreSQL uses deployment/scripts/ (pg_dump)."""
import gzip
import os
import shutil
import sqlite3
import zlib
from pathlib import Path

from backend.security.crypto import new_token

MAX_BYTES = 1024**3


class InvalidBackup(Exception):
    pass


def create(db_file: Path, target: Path) -> None:
    raw = target.with_suffix(".tmp")
    raw.unlink(missing_ok=True)
    source = sqlite3.connect(db_file)
    try:
        source.execute("VACUUM INTO ?", (str(raw),))
    finally:
        source.close()
    with open(raw, "rb") as f, gzip.open(target, "wb") as out:
        shutil.copyfileobj(f, out)
    raw.unlink()


def stage_restore(archive: Path, db_file: Path) -> None:
    """Validates a backup and leaves it for apply_pending() to swap in at the next start."""
    pending = db_file.with_suffix(".restore")
    candidate = db_file.with_suffix(".candidate")
    try:
        with gzip.open(archive, "rb") as f, open(candidate, "wb") as out:
            size = 0
            while chunk := f.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_BYTES:
                    raise InvalidBackup("Fayl juda katta.")
                out.write(chunk)
        conn = sqlite3.connect(candidate)
        try:
            if conn.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
                raise InvalidBackup("Zaxira fayli buzilgan.")
            tables = {row[0] for row in conn.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            if not {"music", "channels", "devices", "settings", "alembic_version"} <= tables:
                raise InvalidBackup("Bu MY MUSIC zaxirasi emas.")
            # A new epoch makes phones re-read the whole feed: the revision counter just went back in time.
            conn.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('epoch', ?)", (new_token(),))
            conn.commit()
        finally:
            conn.close()
        os.replace(candidate, pending)
    except (gzip.BadGzipFile, EOFError, zlib.error, sqlite3.DatabaseError) as e:
        raise InvalidBackup("Zaxira faylini o'qib bo'lmadi.") from e
    finally:
        candidate.unlink(missing_ok=True)


def apply_pending(db_file: Path) -> bool:
    pending = db_file.with_suffix(".restore")
    if not pending.exists():
        return False
    if db_file.exists():
        create(db_file, db_file.with_suffix(".before-restore.gz"))
    for suffix in ("-wal", "-shm"):
        db_file.with_name(db_file.name + suffix).unlink(missing_ok=True)
    os.replace(pending, db_file)
    return True
