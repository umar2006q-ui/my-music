import json
import logging
import re
from datetime import datetime, timezone

# Bot tokens, speech recognition keys, Telethon string sessions, API hashes and bearer tokens.
_SECRETS = re.compile(r"\b(?:gsk|sk)_\w{16,}|\d{6,}:[\w-]{30,}|\b1[\w-]{200,}={0,2}|\b[0-9a-f]{32}\b|(?<=Bearer )\S+", re.I)


def redact(text: str) -> str:
    return _SECRETS.sub("[REDACTED]", text)


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        entry = {
            "time": datetime.now(timezone.utc).isoformat(),
            "level": record.levelname,
            "logger": record.name,
            "message": record.getMessage(),
        }
        if record.exc_info:
            entry["exception"] = self.formatException(record.exc_info)
        return redact(json.dumps(entry, ensure_ascii=False))


def setup_logging() -> None:
    handler = logging.StreamHandler()
    handler.setFormatter(JsonFormatter())
    logging.basicConfig(level=logging.INFO, handlers=[handler], force=True)
    for noisy in ("telethon", "aiogram.event", "httpx"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
