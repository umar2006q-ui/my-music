"""Everything except the account login: channel, import, library, storage, devices, backup."""
import asyncio
import shutil
import tempfile
from pathlib import Path

from aiogram import Bot, F, Router
from aiogram.filters import CommandStart, StateFilter
from aiogram.fsm.context import FSMContext
from aiogram.fsm.state import State, StatesGroup
from aiogram.types import (
    CallbackQuery, CopyTextButton, FSInputFile, InlineKeyboardButton, InlineKeyboardMarkup, Message,
)
from sqlalchemy import select

from backend.app import App
from backend.bot import ui
from backend.bot.account import forget
from backend.database.models import ErrorLog
from backend.services import backup, devices, library, transcribe
from backend.telegram.service import CHANNEL_LINK, LoginError

router = Router()
PAGE = 8
IMPORT_STATUS = {
    "idle": "boshlanmagan", "running": "tarix ko'rib chiqilmoqda",
    "paused": "to'xtatib turilgan", "completed": "tugagan, yangi musiqalar kuzatilmoqda",
}
FIELDS = {"title": "nomi", "artist": "ijrochisi", "album": "albomi"}


class Ask(StatesGroup):
    link = State()
    lyrics_key = State()
    search = State()
    edit = State()
    restore = State()


@router.message(CommandStart())
async def start(message: Message):
    await message.answer("MY MUSIC boshqaruvi.\n\n1. Akkauntni ulang\n2. Kanal havolasini yuboring\n3. Importni boshlang\n"
                         "4. «API va qurilmalar» bo'limidan telefonni ulang", reply_markup=ui.menu())


@router.callback_query(F.data == "close")
async def close(call: CallbackQuery):
    await call.answer()
    await call.message.delete()


# --- source channel ---

@router.message(F.text == ui.CHANNEL)
async def channel(message: Message, state: FSMContext, app: App):
    selected = await app.tg.selected_channel()
    voice = await app.db.get("include_voice") == "1"
    if selected is None:
        await ask_link(message, state)
        return
    await message.answer(
        f"Kanal: {selected.title}\nID: -100{selected.id}\nHolat: {IMPORT_STATUS[selected.status]}",
        reply_markup=ui.buttons(
            [("🔁 Almashtirish", "ch:link"), ("✔️ Ruxsatni tekshirish", "ch:check")],
            [(f"🎙 Ovozli xabarlar: {'yoqilgan' if voice else 'o‘chirilgan'}", "ch:voice")],
            [("Kanalni uzish", "ch:unlink")]))


async def ask_link(message: Message, state: FSMContext) -> None:
    await state.set_state(Ask.link)
    await message.answer("Kanalingiz havolasini yuboring. Musiqa faqat shu kanaldan olinadi.\n\n"
                         "Ochiq kanal: https://t.me/kanal_nomi yoki @kanal_nomi\n"
                         "Yopiq kanal: taklif havolasi (https://t.me/+…) yoki kanaldagi istalgan post havolasi")


# ch:list and ch:set are buttons of the old channel list that may still be in the chat.
@router.callback_query(F.data.regexp(r"^ch:(link|list|set)"))
async def channel_link(call: CallbackQuery, state: FSMContext):
    await call.answer()
    await ask_link(call.message, state)


@router.message(Ask.link, F.text)
@router.message(StateFilter(None), F.text.regexp(CHANNEL_LINK, mode="search"))
async def channel_set(message: Message, state: FSMContext, app: App):
    try:
        selected = await app.tg.select_channel(message.text)
    except LoginError as e:
        await message.answer(f"❌ {e}")
        return
    await state.set_state(None)
    app.collector.wake.set()
    await message.answer(f"✅ Tanlandi: {selected.title}\nImport: {IMPORT_STATUS[selected.status]}",
                         reply_markup=ui.buttons([("▶️ To'liq importni boshlash", "imp:start")]))


@router.callback_query(F.data == "ch:check")
async def channel_check(call: CallbackQuery, app: App):
    selected = await app.tg.selected_channel()
    ok = bool(selected and app.tg.connected and await app.tg.can_read(selected))
    await call.answer("✅ Kanalni o'qish mumkin" if ok else "❌ Kanalni o'qib bo'lmadi", show_alert=True)


@router.callback_query(F.data == "ch:voice")
async def channel_voice(call: CallbackQuery, app: App):
    enabled = await app.db.get("include_voice") != "1"
    await app.db.set("include_voice", "1" if enabled else "0")
    await call.answer(f"Ovozli xabarlar {'endi yig‘iladi' if enabled else 'yig‘ilmaydi'}. "
                      "Bu keyin ko'riladigan xabarlarga ta'sir qiladi.", show_alert=True)


@router.callback_query(F.data == "ch:unlink")
async def channel_unlink(call: CallbackQuery, app: App):
    await call.answer()
    await app.db.set("channel_id", None)
    await call.message.edit_text("Kanal uzildi. Yig'ilgan musiqalar va import joyi saqlanib qoldi.")


# --- import ---

async def begin_import(message: Message, app: App) -> None:
    if not app.tg.connected:
        await message.answer("Avval Telegram akkauntni ulang.")
        return
    if await app.collector.start():
        await message.answer("▶️ Import eng eski xabardan boshlandi.")
        return
    selected = await app.tg.selected_channel()
    await message.answer(f"Import holati: {IMPORT_STATUS[selected.status]}." if selected else "Avval «Manba kanal» bo'limida kanal havolasini yuboring.")


@router.message(F.text == ui.START)
async def import_start(message: Message, app: App):
    await begin_import(message, app)


@router.callback_query(F.data == "imp:start")
async def import_start_button(call: CallbackQuery, app: App):
    await call.answer()
    await begin_import(call.message, app)


@router.message(F.text == ui.PAUSE)
async def import_pause(message: Message, app: App):
    done = await app.collector.pause()
    await message.answer("⏸ To'xtatildi. Boshlangan fayl yuklab bo'linadi." if done else "Hozir to'xtatadigan jarayon yo'q.")


@router.message(F.text == ui.RESUME)
async def import_resume(message: Message, app: App):
    done = await app.collector.resume()
    await message.answer("▶️ To'xtagan joyidan davom etmoqda." if done else "To'xtatib turilgan import yo'q.")


@router.message(F.text == ui.SYNC)
async def sync_status(message: Message, app: App):
    selected, data = await app.tg.selected_channel(), await library.stats(app.db)
    lines = [
        f"Telegram: {'🟢 ulangan' if app.tg.connected else '🔴 ulanmagan'}",
        f"Kanal: {selected.title if selected else 'tanlanmagan'}",
        f"Import: {IMPORT_STATUS[selected.status] if selected else '—'}",
        "",
        f"Ko'rilgan xabarlar: {data['messages_scanned']}",
        f"Topilgan audio: {data['detected']}",
        f"Tayyor: {data['ready']} ({ui.size(data['total_bytes'])})",
        f"Navbatda: {data['pending']}",
        f"Xato: {data['failed']}",
        f"Nusxalar: {data['duplicates']}",
        f"Oxirgi sinxronlash: {ui.when(data['last_sync_at'])}",
    ]
    async with app.db.read() as s:
        for device in await devices.active(app.db):
            p = await library.device_progress(s, device.id)
            lines += ["", f"📱 {device.name}: {p['downloaded_count']} ta yuklangan, {p['pending_count']} ta kutmoqda"
                      + (" (telefonda joy kam)" if device.paused_low_storage else "")]
    rows = [[("🛑 Importni bekor qilish", "imp:cancel")]] if selected and selected.status in ("running", "paused") else []
    await message.answer("\n".join(lines), reply_markup=ui.buttons(*rows) if rows else None)


@router.callback_query(F.data == "imp:cancel")
async def import_cancel(call: CallbackQuery):
    await call.answer()
    await call.message.answer("Import bekor qilinsinmi? Navbat tozalanadi va keyingi import boshidan boshlanadi. "
                              "Tayyor musiqalar qoladi.", reply_markup=ui.confirm("imp:cancel!"))


@router.callback_query(F.data == "imp:cancel!")
async def import_cancel_yes(call: CallbackQuery, app: App):
    await call.answer()
    await app.collector.cancel()
    await call.message.edit_text("Import bekor qilindi.")


@router.message(F.text == ui.RETRY)
async def retry(message: Message, app: App):
    rows = await library.failed(app.db)
    count = await library.retry_failed(app.db)
    app.downloader.wake.set()
    if not count:
        await message.answer("Xato bo'lgan yuklash yo'q.")
        return
    listing = "\n".join(f"• {ui.short(m.filename)}: {ui.short(m.error or '?', 80)}" for m in rows)
    await message.answer(f"♻️ {count} ta fayl qayta navbatga qo'yildi.\n\nOxirgi xatolar:\n{listing}")


# --- library ---

def pager(prefix: str, offset: int, total: int) -> list[tuple[str, str]]:
    row = [("⬅️", f"{prefix}{offset - PAGE}")] if offset else []
    return row + ([("➡️", f"{prefix}{offset + PAGE}")] if offset + PAGE < total else [])


async def show_page(message: Message, app: App, query: str, offset: int, edit: bool = False) -> None:
    items, total = await library.page(app.db, library.matching(query), PAGE, offset)
    if not items:
        await message.answer("Hech narsa topilmadi.")
        return
    rows = [[(ui.short(f"{m.artist} — {m.title}" if m.artist else m.title), f"m:{m.id}")] for m in items]
    text = f"{'«' + query + '»: ' if query else 'Kutubxona: '}{total} ta musiqa"
    markup = ui.buttons(*rows, pager("lib:", offset, total))
    await (message.edit_text(text, reply_markup=markup) if edit else message.answer(text, reply_markup=markup))


@router.message(F.text == ui.LIBRARY)
async def show_library(message: Message, state: FSMContext, app: App):
    await state.update_data(query="")
    await show_page(message, app, "", 0)


@router.callback_query(F.data.startswith("lib:"))
async def library_page(call: CallbackQuery, state: FSMContext, app: App):
    await call.answer()
    await show_page(call.message, app, (await state.get_data()).get("query", ""), int(call.data[4:]), edit=True)


@router.message(F.text.in_({ui.SEARCH, ui.DELETE}))
async def ask_search(message: Message, state: FSMContext):
    await state.set_state(Ask.search)
    await message.answer("Qo'shiq, ijrochi yoki albom nomini yozing:" if message.text == ui.SEARCH
                         else "O'chiriladigan musiqa nomini yozing, keyin ro'yxatdan tanlab 🗑 bosing:")


@router.message(Ask.search, F.text)
async def search(message: Message, state: FSMContext, app: App):
    await state.set_state(None)
    await state.update_data(query=message.text[:100])
    await show_page(message, app, message.text[:100], 0)


@router.callback_query(F.data.startswith("m:"))
async def music_card(call: CallbackQuery, app: App):
    await call.answer()
    m = await library.get_ready(app.db, int(call.data[2:]))
    if m is None:
        await call.message.answer("Bu musiqa o'chirilgan.")
        return
    await call.message.answer(
        f"#{m.id}\nNomi: {m.title}\nIjrochi: {m.artist or '—'}\nAlbom: {m.album or '—'}\n"
        f"Davomiyligi: {int(m.duration) // 60}:{int(m.duration) % 60:02}\nFormat: {m.format}, {ui.size(m.file_size)}\n"
        f"E'lon qilingan: {ui.when(m.published_at)}\nServerda: {'bor' if m.path else 'faqat Telegramda'}",
        reply_markup=ui.buttons(
            [("✏️ Nomi", f"edit:title:{m.id}"), ("✏️ Ijrochi", f"edit:artist:{m.id}"), ("✏️ Albom", f"edit:album:{m.id}")],
            [("🗑 O'chirish", f"del:{m.id}")]))


@router.callback_query(F.data.startswith("edit:"))
async def edit_field(call: CallbackQuery, state: FSMContext):
    await call.answer()
    _, name, music_id = call.data.split(":")
    await state.set_state(Ask.edit)
    await state.update_data(field=name, music_id=int(music_id))
    await call.message.answer(f"Musiqaning yangi {FIELDS[name]}ni yuboring:")


@router.message(Ask.edit, F.text)
async def edited(message: Message, state: FSMContext, app: App):
    data = await state.get_data()
    value = message.text.strip()[:512]
    if not value:
        await message.answer("Bo'sh bo'lmasin. Qayta yuboring:")
        return
    await state.set_state(None)
    music = await library.edit(app.db, data["music_id"], {data["field"]: value})
    await message.answer(f"✅ Saqlandi: {music.artist or '—'} — {music.title}" if music else "Bu musiqa o'chirilgan.")


@router.callback_query(F.data.startswith("del:"))
async def delete_ask(call: CallbackQuery):
    await call.answer()
    await call.message.answer("Musiqa serverdan o'chirilsinmi? Telefondagi nusxasi qoladi.",
                              reply_markup=ui.confirm(f"del!{call.data[4:]}"))


@router.callback_query(F.data.startswith("del!"))
async def delete_yes(call: CallbackQuery, app: App):
    await call.answer()
    done = await library.remove(app.db, app.settings.files_dir, int(call.data[4:]))
    await call.message.edit_text("🗑 O'chirildi." if done else "Allaqachon o'chirilgan.")


# --- storage, devices, health ---

@router.message(F.text == ui.STORAGE)
async def storage(message: Message, app: App):
    data, disk, days = await library.stats(app.db), shutil.disk_usage(app.settings.data_dir), await app.retention_days()
    await message.answer(
        f"Kutubxona hajmi: {ui.size(data['total_bytes'])}\n"
        f"Serverda turgan fayllar: {data['staged_files']} ta, {ui.size(data['staged_bytes'])}\n"
        f"Serverda bo'sh joy: {ui.size(disk.free)} / {ui.size(disk.total)}\n"
        f"Zaxira chegarasi: {app.settings.min_free_mb} MB\n\n"
        f"Saqlash qoidasi: {f'barcha telefonlar tasdiqlagandan {days} kun keyin serverdan o‘chadi' if days else 'doim saqlanadi'}.\n"
        "Telefondagi musiqa hech qachon avtomatik o'chirilmaydi.",
        reply_markup=ui.buttons([("Doim", "keep:0"), ("1 kun", "keep:1"), ("7 kun", "keep:7"), ("30 kun", "keep:30")]))


@router.callback_query(F.data.startswith("keep:"))
async def set_retention(call: CallbackQuery, app: App):
    days = call.data[5:]
    await app.db.set("retention_days", days)
    await call.answer(f"Saqlandi: {'doim saqlanadi' if days == '0' else days + ' kun'}", show_alert=True)


# --- lyrics ---

@router.message(F.text == ui.LYRICS)
async def lyrics(message: Message, app: App):
    data, off = await app.lyrics.stats(), await app.db.get("lyrics_off") == "1"
    key, blocked = await app.db.get_secret("lyrics_key"), await app.db.get("lyrics_blocked")
    service = {"groq": "Groq (Whisper)", "elevenlabs": "ElevenLabs (Scribe)"}.get(transcribe.provider(key or ""))
    text = (f"Subtitrli qo'shiqlar: {data['done']}\nTekshirilmoqda: {data['queued']}\n"
            f"Bepul bazada yo'q: {data['missing']} ({data['missing_seconds'] / 3600:.1f} soat audio)\n"
            f"So'zi yo'q: {data['none']}\nXato: {data['failed']}\n\n"
            f"Eshitib yozish: {service + (' — to‘xtagan, kalitni tekshiring' if blocked else '') if service else 'yoqilmagan'}"
            f"{chr(10) + 'Subtitrlar o‘chirib qo‘yilgan' if off else ''}")
    if not service:
        text += "\n\nBepul bazada yo'q qo'shiqlarni sun'iy intellekt eshitib yozishi uchun kalit kiriting."
    await message.answer(text, reply_markup=ui.buttons(
        [("🔑 Kalit kiritish", "lyr:key")] + ([("Kalitni o'chirish", "lyr:nokey")] if key else []),
        [("♻️ Qayta urinish", "lyr:retry")] if data["failed"] or blocked else [],
        [("▶️ Yoqish" if off else "⏸ To'xtatish", "lyr:switch")]))


@router.callback_query(F.data == "lyr:key")
async def lyrics_key_ask(call: CallbackQuery, state: FSMContext):
    await call.answer()
    await state.set_state(Ask.lyrics_key)
    await call.message.answer(
        "Kalitni yuboring (xabaringiz darhol o'chiriladi):\n\n"
        "• Groq, gsk_… bilan boshlanadi: console.groq.com/keys\n"
        "• ElevenLabs, sk_… bilan boshlanadi: elevenlabs.io → API Keys. Pullik, taxminan $0.20 / soat audio\n\n"
        "Bepul bazada topilmagan qo'shiqlar shu xizmatga yuboriladi va u matnini yozib beradi.")


@router.message(Ask.lyrics_key, F.text)
async def lyrics_key_set(message: Message, state: FSMContext, app: App):
    await forget(message)
    key = message.text.strip()
    if transcribe.provider(key) is None or not key.isascii() or len(key.split()) != 1:
        await message.answer("❌ Bu kalit emas. Kalit gsk_ yoki sk_ bilan boshlanadi. Qayta yuboring:")
        return
    await state.set_state(None)
    await app.lyrics.set_key(key)
    await message.answer("✅ Kalit shifrlab saqlandi. Subtitrlar birma-bir yozilmoqda.")


@router.callback_query(F.data.in_({"lyr:nokey", "lyr:retry", "lyr:switch"}))
async def lyrics_action(call: CallbackQuery, app: App):
    await call.answer("✅ Bajarildi")
    if call.data == "lyr:nokey":
        await app.lyrics.set_key(None)
    elif call.data == "lyr:retry":
        await app.lyrics.reset()
    else:
        await app.db.set("lyrics_off", None if await app.db.get("lyrics_off") == "1" else "1")
        app.lyrics.wake.set()
    await call.message.delete()
    await lyrics(call.message, app)


@router.message(F.text == ui.DEVICES)
async def device_list(message: Message, app: App):
    active = await devices.active(app.db)
    text = [f"API manzili: {app.settings.public_url}", "", "Ulangan qurilmalar:" if active else "Qurilma ulanmagan."]
    text += [f"• {d.name}, oxirgi aloqa {ui.when(d.last_seen_at)}" for d in active]
    await message.answer("\n".join(text), reply_markup=ui.buttons(
        [("➕ Telefonni ulash", "dev:pair")], *[[(f"🚫 Uzish: {ui.short(d.name, 30)}", f"dev:rm:{d.id}")] for d in active]))


@router.callback_query(F.data == "dev:pair")
async def pair(call: CallbackQuery, app: App):
    await call.answer()
    link = f"{app.settings.public_url.rstrip('/')}#{await devices.create_pairing_code(app.db)}"
    await call.message.answer(
        f"MY MUSIC ilovasini oching va shu ulanish kodini to'liq qo'ying:\n\n{link}\n\n"
        f"Kod bir marta ishlaydi va {devices.PAIRING_MINUTES} daqiqada eskiradi.",
        reply_markup=InlineKeyboardMarkup(inline_keyboard=[
            [InlineKeyboardButton(text="📋 Nusxa olish", copy_text=CopyTextButton(text=link))]]))


@router.callback_query(F.data.startswith("dev:rm:"))
async def unpair_ask(call: CallbackQuery):
    await call.answer()
    await call.message.answer("Qurilma uzilsinmi? Undagi musiqalar qoladi, lekin yangilari kelmaydi.",
                              reply_markup=ui.confirm(f"dev:rm!{call.data[7:]}"))


@router.callback_query(F.data.startswith("dev:rm!"))
async def unpair(call: CallbackQuery, app: App):
    await call.answer()
    await devices.revoke(app.db, int(call.data[7:]))
    await call.message.edit_text("Qurilma uzildi.")


@router.message(F.text == ui.HEALTH)
async def health(message: Message, app: App):
    names = {"telegram": "Telegram aloqasi", "collector": "Kanal kuzatuvi", "downloader": "Yuklovchi", "maintenance": "Xizmat ishlari",
             "lyrics": "Subtitr yaratish"}
    lines = [f"{'🟢' if ok else '🔴'} {names[name]}" for name, ok in app.worker_health().items()]
    disk = shutil.disk_usage(app.settings.data_dir)
    lines += [f"{'🟢' if app.tg.connected else '🔴'} Shaxsiy akkaunt", "🟢 Bot va baza",
              f"Bo'sh joy: {ui.size(disk.free)}", f"Ish vaqti: {app.uptime // 3600} soat {app.uptime % 3600 // 60} daqiqa"]
    await message.answer("\n".join(lines))


@router.message(F.text == ui.ERRORS)
async def errors(message: Message, app: App):
    async with app.db.read() as s:
        rows = list(await s.scalars(select(ErrorLog).order_by(ErrorLog.id.desc()).limit(15)))
    text = "\n\n".join(f"{ui.when(e.created_at)} [{e.source}]\n{ui.short(e.message, 200)}" for e in rows)
    await message.answer(text or "Xatolar yo'q ✅")


# --- backup ---

@router.message(F.text == ui.BACKUP)
async def backup_menu(message: Message, app: App):
    if app.settings.db_file is None:
        await message.answer("PostgreSQL ishlatilmoqda: zaxira uchun deployment/scripts/backup.sh skriptidan foydalaning.")
        return
    await message.answer("Zaxirada kutubxona, sozlamalar va shifrlangan sessiya bor. Audio fayllar va shifrlash kaliti "
                         "(keys/master.key) kirmaydi: kalitni alohida saqlang.",
                         reply_markup=ui.buttons([("⬇️ Zaxira olish", "bk:make"), ("⬆️ Tiklash", "bk:restore")]))


@router.callback_query(F.data == "bk:make")
async def backup_make(call: CallbackQuery, app: App):
    await call.answer("Tayyorlanmoqda…")
    with tempfile.TemporaryDirectory() as tmp:
        target = Path(tmp) / "mymusic-backup.db.gz"
        await asyncio.to_thread(backup.create, app.settings.db_file, target)
        await call.message.answer_document(FSInputFile(target), caption="🗄 MY MUSIC zaxirasi")


@router.callback_query(F.data == "bk:restore")
async def backup_restore(call: CallbackQuery, state: FSMContext):
    await call.answer()
    await state.set_state(Ask.restore)
    await call.message.answer("Zaxira faylini (mymusic-backup.db.gz) yuboring. Hozirgi baza uning o'rniga almashadi "
                              "(nusxasi serverda qoladi) va tizim qayta ishga tushadi.")


@router.message(Ask.restore, F.document)
async def restore_file(message: Message, state: FSMContext, app: App, bot: Bot):
    if message.document.file_size > 20 * 1024**2:
        await message.answer("Botlar 20 MB dan katta faylni qabul qila olmaydi. docs/BACKUP.md dagi usulni ishlating.")
        return
    with tempfile.TemporaryDirectory() as tmp:
        archive = Path(tmp) / "restore.gz"
        await bot.download(message.document, archive)
        try:
            await asyncio.to_thread(backup.stage_restore, archive, app.settings.db_file)
        except backup.InvalidBackup as e:
            await message.answer(f"❌ {e}")
            return
    await state.clear()
    await message.answer("✅ Zaxira tekshirildi. Tizim qayta ishga tushmoqda…")
    app.restart.set()
