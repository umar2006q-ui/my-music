# O'rnatish

## Kerak bo'ladi

1. **Doim yoniq VPS**: Ubuntu 22.04+ yoki Debian 12+, 1 GB RAM. Disk musiqangiz hajmidan kattaroq bo'lsin (yoki botda «Xotira» bo'limidan saqlash muddatini qo'ying).
2. **Bot tokeni**: Telegramda @BotFather → `/newbot`.
3. **Telegram ID raqamingiz**: @userinfobot.
4. **API ID va API Hash**: <https://my.telegram.org> → *API development tools*. Ular serverga emas, botning o'ziga kiritiladi.

Domen shart emas: `203-0-113-7.sslip.io` ko'rinishidagi bepul manzil serveringiz IP'siga ishora qiladi va HTTPS sertifikatini Caddy o'zi oladi. 80 va 443 portlar ochiq bo'lsin.

## Server (bir marta)

```bash
git clone https://github.com/umar2006q-ui/my-music.git && cd my-music
sudo ./deployment/scripts/install.sh
```

Skript Docker'ni o'rnatadi, token va ID so'raydi, hammasini ishga tushiradi. Server qayta yonsa, tizim o'zi ko'tariladi. Bundan keyin hamma ish bot orqali.

Serverni yangilash: `sudo ./deployment/scripts/update.sh`.

PostgreSQL kerak bo'lsa: `.env` da `POSTGRES_PASSWORD` ni to'ldiring va `sudo ./deployment/scripts/compose.sh up -d` ni ishga tushiring. SQLite bazasi o'zi ko'chmaydi: importni qaytadan boshlaysiz.

## VPS o'rniga telefonda (Termux)

Termux'ni [F-Droid](https://f-droid.org/packages/com.termux/) dan o'rnating va unda:

```bash
curl -fsSL https://raw.githubusercontent.com/umar2006q-ui/my-music/main/deployment/scripts/termux.sh -o my-music.sh
bash my-music.sh
```

Keyingi safar ham `bash my-music.sh`: yangilaydi va ishga tushiradi. Server faqat shu telefondagi ilovaga xizmat qiladi (`127.0.0.1`) va Termux ochiq turganda ishlaydi. Musiqa telefonda ikki marta saqlanadi: serverda va ilovada; «Xotira» bo'limida saqlash muddatini qo'ying. Termux o'chirilsa, server ma'lumotlari ham o'chadi.

## Bot

1. Botga `/start` yuboring.
2. **Telegram akkauntni ulash**: API ID, API Hash, telefon raqami, kod, kerak bo'lsa 2FA paroli. Kod faqat **tugmalar bilan** kiritiladi: Telegram chatga yozib yuborilgan kirish kodini bekor qiladi.
3. **Manba kanal** → kanalingiz havolasini yuboring (`https://t.me/nom`; yopiq kanal uchun taklif yoki post havolasi) → **To'liq importni boshlash**. Eng eski xabardan boshlanadi, tugagach yangi musiqalar kuzatiladi.

## Telefon

1. APK'ni yuklab o'rnating: `https://github.com/umar2006q-ui/my-music/releases/latest/download/my-music.apk`
2. Botda **API va qurilmalar → Telefonni ulash**, kodni nusxalang.
3. Ilovada **Sozlamalar → Ulanish kodi** ga qo'ying.

Ba'zi telefonlar (Xiaomi, Huawei, Samsung) fon ishini cheklaydi: telefon sozlamalarida MY MUSIC uchun batareya cheklovini olib tashlang.

## Subtitrlar

Hech narsa sozlamasangiz ham server mashhur qo'shiqlar matnini bepul bazadan oladi. Qolganini sun'iy intellekt yozishi uchun botda **📝 Subtitrlar** → **🔑 Kalit kiritish** ni bosib, Groq (`gsk_…`, console.groq.com/keys) yoki ElevenLabs (`sk_…`) kalitini yuboring. Matn pleyerda **Matn** tugmasida ko'rinadi.

## Yangi APK chiqarish

Repo **public** bo'lishi kerak, aks holda ilova relizlarni ko'ra olmaydi. Bir marta GitHub'da **Settings → Secrets and variables → Actions → New repository secret**: nomi `KEYSTORE_PASSWORD`, qiymati imzo kaliti paroli.

Shundan keyin `android/` dagi har bir o'zgarish `main` ga tushganda GitHub testlarni o'tkazadi, imzolangan APK yig'adi va reliz chiqaradi. Ilova yangi versiyani o'zi topadi (kuniga bir marta va har ochilganda) va ichidan yuklab o'rnatadi. Android har safar o'rnatishni tasdiqlashni so'raydi, buni chetlab bo'lmaydi.

**Parolni yo'qotmang.** U bo'lmasa o'rnatilgan ilovani yangilab bo'lmaydi. `android/release.keystore` shu parol bilan shifrlangan.

Kompyuterda yig'ish: `android/` papkasini Android Studio'da oching yoki `./gradlew assembleDebug`.
