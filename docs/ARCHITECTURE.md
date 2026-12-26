# Arxitektura

## Server

Bot, Telethon mijozi, ishchilar va API bitta Python jarayonida (`backend/main.py`). Umumiy holat `backend/app.py` dagi `App` da.

**Ikki xil kirish.** Bot tokeni (Bot API) faqat boshqaruv botini ishlatadi va kanal tarixini o'qiy olmaydi. Shaxsiy akkaunt sessiyasi (MTProto) kanalni o'qiydi. Ular alohida saqlanadi, telefonga hech biri yuborilmaydi.

**Import va kuzatuv bitta skaner** (`workers/collector.py`). U `channels.last_message_id` dan keyingi xabarlarni eskidan yangiga 100 tadan o'qiydi va topilgan audio bilan kursorni bitta tranzaksiyada saqlaydi. Shuning uchun jarayon qayerda uzilsa ham davom etadi. Import tugagach Telethon hodisalari yangi xabarni darhol navbatga qo'yadi, har 2 daqiqalik skaner esa server o'chiq payti chiqqanlarini topadi.

**Navbat = `music` jadvalining o'zi** (`download_status = 'pending'`). Uzilgan fayl to'xtagan joyidan davom etadi. FloodWait va aloqa uzilishi urinish hisoblanmaydi; boshqa xatolarda 5 urinishdan keyin «xato» bo'ladi va botdan qayta yuboriladi.

**Nusxalar.** `(kanal, xabar, hujjat)` yagona; tayyor fayllar orasida SHA-256 ham yagona.

| Holat | Ma'nosi |
|---|---|
| `processing_status` | queued → ready / duplicate / failed; deleted = egasi o'chirgan |
| `download_status` | pending → downloading → done / failed; evicted = serverdan olib tashlangan, kerak bo'lsa Telegramdan qayta olinadi |

**Tahrir va o'chirish.** Telegramda o'chirilgan xabarning tayyor musiqasi kutubxonada qoladi. Xabardagi fayl almashtirilsa, yangi yozuv qo'shiladi, eskisi qoladi.

## API (`/api/v1`, Bearer token)

| | |
|---|---|
| `GET health` | ochiq |
| `POST device/register` | bir martalik kod → token |
| `GET music`, `music/search?q=`, `music/recent`, `music/{id}`, `music/{id}/metadata` | `limit`, `offset`, `artist`, `album`, `format` |
| `PATCH music/{id}/metadata`, `DELETE music/{id}` | |
| `GET music/{id}/download` | `Range`, `ETag` = SHA-256; 503 = fayl Telegramdan qayta olinmoqda |
| `GET sync/updates?cursor=`, `sync/status` | o'zgarishlar lentasi |
| `GET music/{id}/lyrics`, `POST music/{id}/lyrics` | LRC matn; `POST` qayta yozdiradi (409 = kalit yo'q) |
| `PUT`/`GET device/backup` | sevimlilar va playlistlar nusxasi |
| `POST device/sync`, `device/acknowledge`, `GET device/storage` | |
| `GET library/stats`, `library/download-queue`, `system/status` | |

**Bosqichma-bosqich sinxronlash.** Har bir ko'rinadigan o'zgarish `revision` raqamini oladi. Telefon faqat o'z kursoridan keyingilarini so'raydi. Server zaxiradan tiklansa `epoch` o'zgaradi va telefon lentani boshidan o'qiydi; fayllar SHA-256 bo'yicha taniladi, qayta yuklanmaydi.

## Android

`SyncEngine`: lentani olish → joyni tekshirish → `.part` ga yuklash → hajm va SHA-256 → nomini almashtirish → bazaga yozish → serverga tasdiq. `SyncWorker` uni har 15 daqiqada (Android ruxsat bergan paytda) va ilova ochiq payti har 2 daqiqada ishga tushiradi. Joy chegaradan kam bo'lsa navbat to'xtaydi va keyingi safar tekshiriladi. Musiqa fayli faqat foydalanuvchi «Telefondan o'chirish»ni tasdiqlaganda o'chadi (`REMOVED`) va o'zi qayta yuklanmaydi. «Faqat tanlaganlarim» yoqilsa yangi qo'shiqlar `HELD` holatida kutadi.

Baza kaliti server ID'si emas, fayl SHA-256'i. Shuning uchun server almashsa ham sevimlilar va playlistlar saqlanadi.

`PlaybackService` (Media3 `MediaLibraryService`, Android Auto uchun ham) fon ijrosi, bildirishnoma, qulf ekrani va quloqchin tugmalarini boshqaradi. Navbat va joy saqlanadi.

`Tuner` uyqu taymeri va A-B takrorni ekran bilan xizmat o'rtasida bo'lishadi. `Leveler` ovozni tenglashtiradi. «Silliq o'tish» ovozni qo'shiq oxirida pasaytirib, boshida ko'taradi (ikki qo'shiq ustma-ust chalinmaydi).

## Subtitrlar

`LyricsWorker` har bir tayyor qo'shiq uchun avval bepul [LRCLIB](https://lrclib.net) bazasidan aynan shu yozuvni (nom, ijrochi, davomiylik ±3 s) izlaydi. Topilmasa va egasi botda kalit kiritgan bo'lsa, fayl Groq (Whisper) yoki ElevenLabs (Scribe) xizmatiga yuboriladi. Til o'zi aniqlanadi, tarjima qilinmaydi. Kalit shifrlangan holda saqlanadi, limiti tugasa ish bir marta ogohlantirib to'xtaydi. Tayyor matn `revision` lentasi orqali telefonga boradi va oflayn ko'rinadi.

Tashqariga chiqadigan ma'lumot: LRCLIB'ga qo'shiq nomi va ijrochisi, kalit kiritilsa tanlangan xizmatga audio fayl. Botdagi «📝 Subtitrlar» → «⏸ To'xtatish» ikkalasini ham o'chiradi.

## Xavfsizlik

- Bot faqat `OWNER_ID` ga va faqat shaxsiy chatda javob beradi.
- API ID, API Hash va sessiya Fernet bilan shifrlangan; kalit alohida volume'da (`keys/master.key`). 2FA paroli va kirish kodi saqlanmaydi, bu xabarlar chatdan o'chiriladi. Tugallanmagan ulanish 5 daqiqada yopiladi.
- Qurilma tokenining faqat xeshi saqlanadi; 90 kun ishlatilmasa eskiradi, botdan bekor qilinadi. Telefonda u Android Keystore kaliti bilan shifrlangan.
- Loglarda token, hash va sessiyaga o'xshash qatorlar yashiriladi. So'rovlar cheklangan (IP uchun 300/daqiqa, ro'yxatdan o'tish 10/daqiqa).
- Ilova faqat HTTPS serverga ulanadi. Yangilanish APK'si SHA-256 bilan tekshiriladi, imzosini Android tekshiradi.

## Ataylab qilinmagan

- **nginx o'rniga Caddy**: sertifikatni o'zi oladi va yangilaydi.
- **Firebase push yo'q**: talabda ixtiyoriy edi va Google loyihasini talab qiladi.
- **Retrofit/Ktor yo'q**: oltita so'rov uchun OkHttp yetarli.
