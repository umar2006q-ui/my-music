# Testlar

```bash
pip install -r requirements-dev.txt
python -m pytest                                              # server, SQLite
TEST_DATABASE_URL=postgresql+psycopg://... python -m pytest   # server, PostgreSQL (baza tozalanadi!)
cd android && ./gradlew testDebugUnitTest                     # ilova
deployment/scripts/e2e.sh                                     # ilova kodi + haqiqiy server
```

Testlar haqiqiy Telegram akkauntiga ulanmaydi: `backend/tests/fakes.py` xotiradagi soxta Telegram.

## Natija (2026-12-26)

| To'plam | O'tdi | Yiqildi | O'tkazib yuborildi |
|---|---|---|---|
| Server, SQLite | 101 | 0 | 0 |
| Server, PostgreSQL 16 | 99 | 0 | 2 (faqat SQLite uchun) |
| Android (Robolectric) | 41 | 0 | 1 (pastdagi e2e) |
| Ilova ↔ haqiqiy server (e2e) | 1 | 0 | 0 |

| Talab | Test |
|---|---|
| Telegram avtorizatsiyasi | `test_bot.py`: telefon, 2FA, QR, xato kod, muddati o'tishi, begona foydalanuvchi |
| Kanal tanlash, tarix, to'xtash va davom etish | `test_bot.py`, `test_collector.py` |
| Audio aniqlash, metadata | `test_audio.py` |
| Nusxalar, yangi xabar, tahrir va o'chirish | `test_collector.py` |
| API avtorizatsiyasi, yuklab olish, Range, retention | `test_api.py` |
| Baza yaxlitligi, migratsiya, zaxira | `test_core.py`, `test_bot.py` |
| Android sinxronlash, uzilish, buzuq fayl, joy yetmasligi | `SyncEngineTest` |
| Oflayn ijro, boshqaruv, navbatni tiklash | `PlaybackTest` |
| Subtitrlar, telefon zaxirasi | `test_lyrics.py`, `SyncEngineTest` |
| Eski bazadan yangisiga o'tish | `MigrationTest` |
| Saralash, nusxalar, kun aralashmasi, ovoz tenglashtirish, matn vaqtlari | `PicksTest` |
| Uyqu taymeri, A-B, bildirishnomadagi yurak, avtomobil ro'yxati | `PlaybackTest` |
| O'zini yangilash | `UpdaterTest` |
| Ekranlar | `ScreensTest` (rasmlar: `android/app/build/screens`) |

## Qo'lda tekshirilgan

- Docker: ishga tushish, HTTPS (Caddy), toza to'xtash; SQLite va PostgreSQL'da `backup.sh` → hammasini o'chirish → `restore.sh`.
- Android 11 emulyatorida release APK (R8): serverga ulanish, fonda yuklash va bildirishnomasi, server o'chiq va tarmoqsiz holatda ekran o'chiq ijro, media tugma, playlist yaratish, 1.0.1 ustidan 1.0.2 ni o'rnatish (musiqa va playlist saqlandi).

## Tekshirilmagan

- Groq xizmati haqiqiy kalit bilan sinalmagan (faqat hujjatdagi javob shakli); ElevenLabs qisqa yaponcha nutqda sinalgan, qo'shiqda aniqligi o'lchanmagan.
- Android Auto haqiqiy avtomobilda.
- Haqiqiy Telegram akkaunti va kanali: buning uchun egasining kodi kerak.
- Haqiqiy telefon: ovoz sifati, qulf ekrani ko'rinishi, quloqchin, ishlab chiqaruvchining batareya cheklovlari.
- Ilova ichidan yangilashning oxirgi qadami (tizim o'rnatuvchisi oynasi) haqiqiy GitHub relizi bilan.
