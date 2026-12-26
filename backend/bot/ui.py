from aiogram.types import InlineKeyboardButton, InlineKeyboardMarkup, KeyboardButton, ReplyKeyboardMarkup

CONNECT = "🔗 Telegram akkauntni ulash"
ACCOUNT = "👤 Akkaunt holati"
API_SETTINGS = "🔑 Telegram API sozlamalari"
CHANNEL = "📡 Manba kanal"
START = "▶️ To'liq importni boshlash"
PAUSE = "⏸ Importni to'xtatib turish"
RESUME = "⏯ Importni davom ettirish"
SYNC = "🔄 Sinxronlash holati"
LIBRARY = "🎵 Musiqa kutubxonasi"
SEARCH = "🔍 Musiqa qidirish"
DELETE = "🗑 Musiqani o'chirish"
RETRY = "♻️ Xatolarni qayta yuklash"
STORAGE = "💾 Xotira"
LYRICS = "📝 Subtitrlar"
DEVICES = "📱 API va qurilmalar"
HEALTH = "❤️ Tizim holati"
ERRORS = "⚠️ Xatolar jurnali"
BACKUP = "🗄 Zaxira va tiklash"
DISCONNECT = "❌ Akkauntni uzish"

MENU = [
    [CONNECT, ACCOUNT], [API_SETTINGS, CHANNEL], [START], [PAUSE, RESUME], [SYNC, LIBRARY],
    [SEARCH, DELETE], [RETRY, STORAGE], [LYRICS], [DEVICES, HEALTH], [ERRORS, BACKUP], [DISCONNECT],
]


def menu() -> ReplyKeyboardMarkup:
    return ReplyKeyboardMarkup(
        keyboard=[[KeyboardButton(text=text) for text in row] for row in MENU],
        resize_keyboard=True, is_persistent=True)


def buttons(*rows: list[tuple[str, str]]) -> InlineKeyboardMarkup:
    """Rows of (text, callback data)."""
    return InlineKeyboardMarkup(
        inline_keyboard=[[InlineKeyboardButton(text=text, callback_data=data) for text, data in row] for row in rows if row])


def confirm(data: str) -> InlineKeyboardMarkup:
    return buttons([("✅ Ha", data), ("Bekor qilish", "close")])


def size(n: float) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return f"{n:.1f} TB"


def when(value) -> str:
    return value.strftime("%d.%m.%Y %H:%M UTC") if value else "hali bo'lmagan"


def short(text: str, limit: int = 45) -> str:
    return text if len(text) <= limit else text[:limit - 1] + "…"
