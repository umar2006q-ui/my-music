import asyncio
import logging
from contextlib import asynccontextmanager
from pathlib import Path

from alembic import command
from alembic.config import Config
from sqlalchemy import event, select, update
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from backend.database.models import Counter, ErrorLog, Setting
from backend.security.crypto import Vault, new_token
from backend.security.logs import redact

log = logging.getLogger(__name__)
MIGRATIONS = Path(__file__).parent / "migrations"


def migrate(url: str) -> None:
    cfg = Config()
    cfg.set_main_option("script_location", str(MIGRATIONS))
    cfg.set_main_option("sqlalchemy.url", url.replace("+aiosqlite", "").replace("%", "%%"))
    command.upgrade(cfg, "head")


class Database:
    def __init__(self, url: str, vault: Vault):
        self.url = url
        self.vault = vault
        self.engine = create_async_engine(url, pool_pre_ping=True)
        self._session = async_sessionmaker(self.engine, expire_on_commit=False)
        # shortcut: writers are serialised in this process, use row locks if the backend is ever split up.
        self._write_lock = asyncio.Lock()
        if self.engine.dialect.name == "sqlite":
            event.listen(self.engine.sync_engine, "connect", _sqlite_pragmas)

    async def start(self) -> None:
        await asyncio.to_thread(migrate, self.url)
        if not await self.get("epoch"):
            await self.set("epoch", new_token())

    @asynccontextmanager
    async def read(self):
        async with self._session() as s:
            yield s

    @asynccontextmanager
    async def tx(self):
        async with self._write_lock, self._session() as s, s.begin():
            yield s

    async def get(self, key: str, default: str | None = None) -> str | None:
        async with self.read() as s:
            row = await s.get(Setting, key)
            return row.value if row else default

    async def set(self, key: str, value: str | None) -> None:
        async with self.tx() as s:
            row = await s.get(Setting, key)
            if value is None:
                if row:
                    await s.delete(row)
            elif row:
                row.value = value
            else:
                s.add(Setting(key=key, value=value))

    async def get_secret(self, key: str) -> str | None:
        value = await self.get(key)
        return self.vault.decrypt(value) if value else None

    async def set_secret(self, key: str, value: str) -> None:
        await self.set(key, self.vault.encrypt(value))

    async def log_error(self, source: str, error: BaseException | str) -> None:
        text = redact(f"{type(error).__name__}: {error}" if isinstance(error, BaseException) else error)[:2000]
        log.error("%s: %s", source, text)
        try:
            async with self.tx() as s:
                s.add(ErrorLog(source=source, message=text))
        except Exception:
            log.exception("could not store the error log")


async def next_revision(s: AsyncSession) -> int:
    """Call inside tx(): the counter and the changed row must commit together."""
    value = await s.scalar(
        update(Counter).where(Counter.name == "revision").values(value=Counter.value + 1).returning(Counter.value)
    )
    if value is None:
        s.add(Counter(name="revision", value=1))
        await s.flush()
        value = 1
    return value


async def current_revision(s: AsyncSession) -> int:
    return await s.scalar(select(Counter.value).where(Counter.name == "revision")) or 0


def _sqlite_pragmas(conn, _record) -> None:
    cur = conn.cursor()
    for pragma in ("journal_mode=WAL", "synchronous=NORMAL", "foreign_keys=ON", "busy_timeout=10000"):
        cur.execute(f"PRAGMA {pragma}")
    cur.close()
