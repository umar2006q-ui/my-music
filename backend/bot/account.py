"""Connecting the owner's personal Telegram account."""
import contextlib
import io
import re

import segno
from aiogram import F, Router
from aiogram.exceptions import TelegramBadRequest
from aiogram.filters import StateFilter
from aiogram.fsm.context import FSMContext
from aiogram.fsm.state import State, StatesGroup
from aiogram.types import BufferedInputFile, CallbackQuery, Message

from backend.app import App
from backend.bot import ui
from backend.telegram.service import LoginError

router = Router()

INTRO = (
    "Shaxsiy akkauntni ulash (MTProto)\n\n"
    "Bot tokeni faqat shu botni boshqaradi va kanal tarixini o'qiy olmaydi. Kanal tarixini o'qish uchun "
    "shaxsiy akkauntingiz alohida sessiya bilan ulanadi. Sessiya serverda shifrlangan holda saqlanadi "
    "va telefon ilovasiga hech qachon yuborilmaydi.\n\n"
)
ASK_ID = "1/5. my.telegram.org → API development tools sahifasidagi API ID raqamini yuboring:"


class Login(StatesGroup):
    api_id = State()
    api_hash = State()
    phone = State()
    code = State()
    password = State()


async def forget(message: Message) -> None:
    with contextlib.suppress(TelegramBadRequest):
        await message.delete()


def keypad() -> object:
    digit = lambda d: (d, f"code:{d}")
    return ui.buttons(
        [digit("1"), digit("2"), digit("3")], [digit("4"), digit("5"), digit("6")],
        [digit("7"), digit("8"), digit("9")], [("⌫", "code:del"), digit("0"), ("✅", "code:ok")],
        [("Bekor qilish", "login:cancel")])


@router.message(F.text == ui.CONNECT)
async def connect(message: Message, state: FSMContext, app: App):
    if await app.db.get("session"):
        await message.answer("Akkaunt allaqachon ulangan. Boshqasini ulasangiz, u eskisining o'rnini egallaydi.",
                             reply_markup=ui.buttons([("Boshqa akkauntni ulash", "login:start")]))
        return
    await begin(message, state, app)


@router.callback_query(F.data == "login:start")
async def reconnect(call: CallbackQuery, state: FSMContext, app: App):
    await call.answer()
    await begin(call.message, state, app)


async def begin(message: Message, state: FSMContext, app: App) -> None:
    if await app.tg.credentials():
        await message.answer(INTRO + "API ID va API Hash saqlangan.")
        await choose_method(message)
    else:
        await state.set_state(Login.api_id)
        await state.update_data(then_login=True)
        await message.answer(INTRO + ASK_ID)


async def choose_method(message: Message) -> None:
    await message.answer("Kirish usulini tanlang:", reply_markup=ui.buttons(
        [("📞 Telefon raqami", "login:phone")], [("🔳 QR-kod (ikkinchi qurilma kerak)", "login:qr")]))


@router.message(F.text == ui.API_SETTINGS)
async def api_settings(message: Message, app: App):
    creds = await app.tg.credentials()
    text = f"API ID: {str(creds[0])[:2]}•••\nAPI Hash: saqlangan (shifrlangan)" if creds else "API ma'lumotlari kiritilmagan."
    await message.answer(text, reply_markup=ui.buttons([("✏️ O'zgartirish", "login:creds")]))


@router.callback_query(F.data == "login:creds")
async def change_credentials(call: CallbackQuery, state: FSMContext):
    await call.answer()
    await state.set_state(Login.api_id)
    await state.update_data(then_login=False)
    await call.message.answer(ASK_ID)


@router.message(Login.api_id, F.text)
async def got_api_id(message: Message, state: FSMContext):
    await forget(message)
    if not re.fullmatch(r"\d{4,10}", message.text.strip()):
        await message.answer("API ID faqat raqamlardan iborat. Qayta yuboring:")
        return
    await state.update_data(api_id=int(message.text))
    await state.set_state(Login.api_hash)
    await message.answer("2/5. API Hash'ni yuboring (32 belgi). Xabaringiz darhol o'chiriladi:")


@router.message(Login.api_hash, F.text)
async def got_api_hash(message: Message, state: FSMContext, app: App):
    await forget(message)
    api_hash = message.text.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{32}", api_hash):
        await message.answer("API Hash 32 ta 0-9 va a-f belgidan iborat. Qayta yuboring:")
        return
    data = await state.get_data()
    await state.clear()
    await app.tg.set_credentials(data["api_id"], api_hash)
    await message.answer("✅ API ma'lumotlari shifrlab saqlandi.")
    if data.get("then_login"):
        await choose_method(message)
    else:
        await message.answer("Yangi ma'lumotlar akkauntni keyingi ulashda ishlatiladi.")


async def open_login(call: CallbackQuery, state: FSMContext, app: App) -> bool:
    async def expired() -> None:
        await state.clear()
        await call.message.answer("⌛️ Ulanish vaqti tugadi. Boshidan boshlang.")

    try:
        await app.tg.begin_login(expired)
        return True
    except LoginError as e:
        await call.message.answer(f"❌ {e}")
        await app.tg.cancel_login()
        return False


@router.callback_query(F.data == "login:phone")
async def by_phone(call: CallbackQuery, state: FSMContext, app: App):
    await call.answer()
    if await open_login(call, state, app):
        await state.set_state(Login.phone)
        await call.message.answer("3/5. Telefon raqamingizni davlat kodi bilan yuboring (+998901234567):")


@router.message(Login.phone, F.text)
async def got_phone(message: Message, state: FSMContext, app: App):
    await forget(message)
    phone = "+" + re.sub(r"\D", "", message.text)
    if not 8 <= len(phone) <= 16:
        await message.answer("Raqam noto'g'ri. Namuna: +998901234567")
        return
    try:
        await app.tg.send_code(phone)
    except LoginError as e:
        await message.answer(f"❌ {e}")
        return
    await state.set_state(Login.code)
    await state.update_data(code="")
    # Telegram cancels a login code that is sent as a chat message, so it is tapped in instead.
    await message.answer(
        "4/5. Telegram yuborgan kodni shu tugmalar bilan kiriting.\n"
        "⚠️ Kodni xabar qilib yozmang: Telegram uni bekor qiladi.\n\nKod: —", reply_markup=keypad())


@router.message(Login.code)
async def typed_code(message: Message):
    await forget(message)
    await message.answer("Kodni xabar qilib yubormang, yuqoridagi raqamli tugmalardan foydalaning.")


@router.callback_query(Login.code, F.data.startswith("code:"))
async def key(call: CallbackQuery, state: FSMContext, app: App):
    code, pressed = (await state.get_data())["code"], call.data.split(":")[1]
    if pressed == "ok":
        await call.answer()
        await submit(call, state, app, code)
        return
    code = code[:-1] if pressed == "del" else (code + pressed)[:8]
    await state.update_data(code=code)
    with contextlib.suppress(TelegramBadRequest):  # "message is not modified"
        await call.message.edit_text(f"4/5. Kodni kiriting va ✅ bosing.\n\nKod: {'●' * len(code) or '—'}",
                                     reply_markup=keypad())
    await call.answer()


async def submit(call: CallbackQuery, state: FSMContext, app: App, code: str) -> None:
    await state.update_data(code="")
    try:
        signed_in = await app.tg.submit_code(code)
    except LoginError as e:
        await call.message.answer(f"❌ {e}")
        return
    if signed_in:
        await connected(call.message, state, app)
    else:
        await ask_password(call.message, state)


async def ask_password(message: Message, state: FSMContext) -> None:
    await state.set_state(Login.password)
    await message.answer("5/5. Ikki bosqichli tekshiruv (2FA) parolini yuboring. Xabar darhol o'chiriladi va saqlanmaydi:")


@router.message(Login.password, F.text)
async def got_password(message: Message, state: FSMContext, app: App):
    await forget(message)
    try:
        await app.tg.submit_password(message.text)
    except LoginError as e:
        await message.answer(f"❌ {e}")
        return
    await connected(message, state, app)


@router.callback_query(F.data == "login:qr")
async def by_qr(call: CallbackQuery, state: FSMContext, app: App):
    await call.answer()
    if not await open_login(call, state, app):
        return
    shown: list[Message] = []

    async def show(url: str) -> None:
        image = io.BytesIO()
        segno.make(url).save(image, kind="png", scale=8, border=4)
        shown.append(await call.message.answer_photo(
            BufferedInputFile(image.getvalue(), "qr.png"),
            caption="Telegram → Sozlamalar → Qurilmalar → Qurilma ulash orqali skanerlang. Kod har 30 soniyada yangilanadi.",
            reply_markup=ui.buttons([("Bekor qilish", "login:cancel")])))
        if len(shown) > 1:
            await forget(shown.pop(0))

    async def done(signed_in: bool) -> None:
        await forget(shown.pop())
        if signed_in:
            await connected(call.message, state, app)
        else:
            await ask_password(call.message, state)

    try:
        await app.tg.start_qr(show, done)
    except LoginError as e:
        await call.message.answer(f"❌ {e}")
        await app.tg.cancel_login()


@router.callback_query(F.data == "login:cancel")
async def cancel(call: CallbackQuery, state: FSMContext, app: App):
    await call.answer("Bekor qilindi")
    await state.clear()
    await app.tg.cancel_login()
    await forget(call.message)


async def connected(message: Message, state: FSMContext, app: App) -> None:
    await state.clear()
    await message.answer(f"✅ Ulandi: {await app.db.get('account_name')}\n\nEndi manba kanalni tanlang.",
                         reply_markup=ui.buttons([("📡 Kanal tanlash", "ch:list:0")]))


@router.message(F.text == ui.ACCOUNT)
async def account(message: Message, app: App):
    if not await app.db.get("session"):
        await message.answer("Akkaunt ulanmagan.")
        return
    await message.answer(f"Akkaunt: {await app.db.get('account_name')}\n"
                         f"Holat: {'🟢 ulangan' if app.tg.connected else '🔴 aloqa yo‘q, qayta ulanmoqda'}")


@router.message(F.text == ui.DISCONNECT, StateFilter("*"))
async def disconnect(message: Message, app: App):
    if not await app.db.get("session"):
        await message.answer("Akkaunt ulanmagan.")
        return
    await message.answer("Akkaunt uzilsinmi? Sessiya o'chadi, yangi musiqa kelmaydi. Yig'ilgan kutubxona qoladi.",
                         reply_markup=ui.confirm("logout"))


@router.callback_query(F.data == "logout")
async def logout(call: CallbackQuery, app: App):
    await call.answer()
    await app.tg.logout()
    await call.message.edit_text("Akkaunt uzildi va sessiya o'chirildi.")
