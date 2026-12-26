# Zaxira va tiklash

**Botdan (SQLite):** «Zaxira va tiklash → Zaxira olish». Bot bazani fayl qilib yuboradi. Audio fayllar kirmaydi: ular Telegramdan qayta olinadi. Tiklash uchun faylni shu bo'limdan qaytarib yuborasiz (20 MB gacha).

Sessiya ochilishi uchun o'sha **shifrlash kaliti** kerak. Uni alohida saqlang:

```bash
docker compose --env-file .env -f deployment/docker-compose.yml exec -T app cat keys/master.key
```

Kalit yo'qolsa, kutubxona baribir tiklanadi, faqat akkauntni qayta ulaysiz.

**Serverdan (hammasi, PostgreSQL ham):**

```bash
sudo ./deployment/scripts/backup.sh                       # backups/<sana>/
sudo ./deployment/scripts/restore.sh backups/<sana>       # yangi serverda ham
```

Papkada `master.key` ham bor: uni begonalarga bermang.

Tiklangandan keyin telefonlar lentani boshidan o'qiydi. Musiqalar qayta yuklanmaydi. Zaxiradan keyin ulangan telefonni botdan qayta ulash kerak.
