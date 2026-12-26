from datetime import timedelta

from sqlalchemy import select, update

from backend.database.db import Database
from backend.database.models import Device, Setting, utcnow
from backend.security.crypto import digest, new_pairing_code, new_token

PAIRING_MINUTES = 15


async def create_pairing_code(db: Database) -> str:
    code = new_pairing_code()
    await db.set("pairing", f"{digest(code)}|{int((utcnow() + timedelta(minutes=PAIRING_MINUTES)).timestamp())}")
    return code


async def register(db: Database, code: str, name: str) -> tuple[Device, str] | None:
    """Exchanges a one-time code for a device token; only the token's hash is stored."""
    async with db.tx() as s:
        row = await s.get(Setting, "pairing")
        if row is None:
            return None
        code_hash, expires = row.value.split("|")
        if digest(code.strip().upper()) != code_hash or utcnow().timestamp() > int(expires):
            return None
        await s.delete(row)
        token = new_token()
        device = Device(name=name, token_hash=digest(token))
        s.add(device)
    return device, token


async def authenticate(db: Database, token: str, idle_days: int) -> Device | None:
    async with db.read() as s:
        device = await s.scalar(select(Device).where(Device.token_hash == digest(token), ~Device.revoked))
    now = utcnow()
    if device is None or device.last_seen_at < now - timedelta(days=idle_days):
        return None
    if device.last_seen_at < now - timedelta(minutes=1):
        async with db.tx() as s:
            await s.execute(update(Device).where(Device.id == device.id).values(last_seen_at=now))
    return device


async def active(db: Database) -> list[Device]:
    async with db.read() as s:
        return list(await s.scalars(select(Device).where(~Device.revoked).order_by(Device.id)))


async def revoke(db: Database, device_id: int) -> None:
    async with db.tx() as s:
        await s.execute(update(Device).where(Device.id == device_id).values(revoked=True))
