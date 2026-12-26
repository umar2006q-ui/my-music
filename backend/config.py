from pathlib import Path

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore", env_ignore_empty=True)

    bot_token: SecretStr
    owner_id: int
    public_url: str = "https://localhost"

    data_dir: Path = Path("data")
    # Kept outside data_dir (own volume) so a leaked database or backup never carries its key.
    master_key_file: Path = Path("keys/master.key")
    database_url: str = ""

    api_host: str = "0.0.0.0"
    api_port: int = 8000
    rate_limit_per_minute: int = Field(300, ge=10)
    token_idle_days: int = Field(90, ge=1)

    download_workers: int = Field(2, ge=1, le=8)
    max_attempts: int = Field(5, ge=1)
    min_free_mb: int = Field(1024, ge=0)
    # 0 keeps staged files forever; N deletes them N days after every active device confirmed.
    retention_days: int = Field(0, ge=0)

    @property
    def db_url(self) -> str:
        return self.database_url or f"sqlite+aiosqlite:///{(self.data_dir / 'mymusic.db').absolute()}"

    @property
    def db_file(self) -> Path | None:
        prefix = "sqlite+aiosqlite:///"
        return Path(self.db_url[len(prefix):]) if self.db_url.startswith(prefix) else None

    @property
    def files_dir(self) -> Path:
        return self.data_dir / "music"
