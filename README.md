# MY MUSIC

Telegram kanalingizdagi musiqani o'zi yig'adigan, telefonga o'zi yuklaydigan va internetsiz ijro etadigan shaxsiy tizim.

**Ilova (APK):** `https://github.com/umar2006q-ui/my-music/releases/latest/download/my-music.apk`

```
Telegram kanal ──MTProto──▶ Server (bitta jarayon) ──HTTPS──▶ Android ilova
                            ├ Telethon: tarix va yangi xabarlar     ├ WorkManager: yangi musiqani yuklash
Siz ──bot tugmalari───────▶ ├ aiogram: yagona admin bot             ├ Room: kutubxona, playlist, tarix
                            ├ navbat, baza, SHA-256                 ├ Media3: oflayn va fon ijrosi
                            └ FastAPI: /api/v1                      └ GitHub Releases: o'zini yangilash
```

| Papka | Nima bor |
|---|---|
| `backend/` | bot, Telethon, REST API, navbat, baza migratsiyalari, testlar |
| `android/` | Kotlin + Jetpack Compose ilova (Android 8.0+) |
| `deployment/` | Docker, Caddy (HTTPS), o'rnatish, zaxira va tiklash skriptlari |
| `docs/` | hujjatlar |

- [O'rnatish](docs/INSTALL.md): server, bot, telefon, APK chiqarish
- [Arxitektura](docs/ARCHITECTURE.md): qanday ishlaydi, API, xavfsizlik
- [Testlar](docs/TESTING.md): nima sinalgan, nima sinalmagan
- [Muammolar](docs/TROUBLESHOOTING.md)
- [Zaxira va tiklash](docs/BACKUP.md)
