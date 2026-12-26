"""The real backend with an in-memory Telegram, for the Android contract test: python -m backend.tests.demo_server FILE"""
import asyncio
import sys
import tempfile
from pathlib import Path

import uvicorn

from backend.api.server import create_api
from backend.app import App
from backend.config import Settings
from backend.services import devices
from backend.tests.conftest import import_all, login
from backend.tests.fakes import FakeClient, World


async def main(link_file: Path) -> None:
    world = World()
    for i in range(250):
        world.add(f"Artist {i % 7} - Song {i}.mp3")
    with tempfile.TemporaryDirectory() as tmp:
        app = App(Settings(_env_file=None, bot_token="1:x", owner_id=1, data_dir=Path(tmp) / "data", min_free_mb=0,
                           rate_limit_per_minute=100_000, master_key_file=Path(tmp) / "key"),
                  lambda *args: FakeClient(world, *args))
        await app.start()
        await login(app)
        await import_all(app)
        server = uvicorn.Server(uvicorn.Config(create_api(app), host="127.0.0.1", port=8765, log_level="warning"))
        serving = asyncio.create_task(server.serve())
        link_file.write_text(f"http://127.0.0.1:8765#{await devices.create_pairing_code(app.db)}")
        await serving


asyncio.run(main(Path(sys.argv[1])))
