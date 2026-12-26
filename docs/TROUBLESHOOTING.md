# Muammolar

Avval botda **Tizim holati** va **Xatolar jurnali** ni ko'ring. Server logi:
`docker compose --env-file .env -f deployment/docker-compose.yml logs --tail 100 app`

| Belgi | Sabab va yechim |
|---|---|
| Bot javob bermayapti | `BOT_TOKEN` yoki `OWNER_ID` xato. `.env` ni tuzating va `update.sh` ni ishga tushiring. |
| «Kod eskirgan» | Kod chatga yozilgan yoki 5 daqiqa o'tgan. Boshidan boshlang va kodni tugmalar bilan kiriting. |
| «Telegram cheklovi: N soniya» | Kod ko'p so'ralgan. Aytilgan vaqtni kuting. |
| «Sessiya bekor qilingan» | Telegram → Qurilmalar dan chiqarib yuborilgan. Akkauntni qayta ulang, import joyi saqlangan. |
| Import sekin | Telegram katta kanallarda tezlikni cheklaydi, tizim kutib davom etadi. |
| «Serverda joy kam» | Diskni kattalashtiring yoki «Xotira» bo'limida saqlash muddatini 1–7 kunga qo'ying. |
| Ilova: «Serverga ulanib bo'lmadi» | Brauzerda `https://DOMEN/api/v1/health` ni oching. Ochilmasa 80/443 portlarni va `logs caddy` ni tekshiring. |
| Ilova: «Qurilma uzilgan» | Botdan yangi ulanish kodi oling. Musiqalar joyida qoladi. |
| Musiqa fonda yuklanmayapti | Batareya cheklovini olib tashlang; «Faqat Wi-Fi» yoqilganini tekshiring. Ilova ochilsa darhol yuklaydi. |
| Yangilanish topilmayapti | Repo public bo'lishi va kamida bitta reliz bo'lishi kerak. |
| «Ilova o'rnatilmadi» | APK boshqa kalit bilan imzolangan. Faqat shu repo relizidagi APK'ni ishlating. |
| GitHub Actions «KEYSTORE_PASSWORD kiritilmagan» | [INSTALL.md](INSTALL.md#yangi-apk-chiqarish) dagi sirni qo'shing. |
