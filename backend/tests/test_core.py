import asyncio
import json
import logging

import pytest
from alembic.autogenerate import compare_metadata
from alembic.migration import MigrationContext

from backend.database.db import next_revision
from backend.database.models import Base
from backend.security.crypto import Vault
from backend.security.logs import JsonFormatter


async def test_migrations_match_the_models(app):
    async with app.db.engine.connect() as conn:
        diff = await conn.run_sync(lambda c: compare_metadata(MigrationContext.configure(c), Base.metadata))
    assert diff == []


async def test_revisions_are_unique_and_rolled_back_with_the_change(app):
    async def bump():
        async with app.db.tx() as s:
            return await next_revision(s)

    assert sorted(await asyncio.gather(*(bump() for _ in range(30)))) == list(range(1, 31))
    with pytest.raises(ZeroDivisionError):
        async with app.db.tx() as s:
            await next_revision(s)
            1 / 0
    assert await bump() == 31


def test_vault_key_is_separate_and_private(tmp_path):
    key = tmp_path / "keys" / "master.key"
    secret = Vault(key).encrypt("sir")
    assert "sir" not in secret and Vault(key).decrypt(secret) == "sir"
    assert key.stat().st_mode & 0o077 == 0
    assert Vault(tmp_path / "other.key").decrypt(secret) is None


def test_logs_hide_secrets():
    text = "token 1234567890:AAEhBOweik6ad9r_QXMENQjcrGbqCr4K-bc hash " + "ab" * 16
    record = logging.LogRecord("x", logging.ERROR, "", 0, text, None, None)
    assert json.loads(JsonFormatter().format(record))["message"] == "token [REDACTED] hash [REDACTED]"
