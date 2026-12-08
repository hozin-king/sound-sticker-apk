# Sound Sticker APK

Satu aplikasi Android untuk stiker WhatsApp bersuara, tanpa server dan tanpa
bot terpisah: pilih video (maks 15 detik) -> aplikasi bikin pasangan stiker
animasi WebP 512x512 + suara Opus -> ketuk stiker di grid untuk mengirimnya
dengan suara ke chat yang dipilih. Semua di dalam APK.

Repo ini publik (hozin-king/sound-sticker-apk), sama seperti sticker-maker.

## Cara kerja

Suara tidak bisa nempel lewat import pack resmi WhatsApp (terbukti di dump:
pack pihak ketiga hanya WebP, tidak ada kolom suara). Jadi aplikasi ini
mengirim stikernya lewat protokol WhatsApp langsung, seperti bot:

- Stiker bersuara = `StickerMessage` biasa + `AudioMessage` lengkap di
  protobuf field 26 (tag 210). Mekanisme ini dari
  [whatsapp-sound-sticker-bot](https://github.com/DavidRamirez206/whatsapp-sound-sticker-bot)
  (`src/sticker-audio-patch.js`), diverifikasi dari dump WhatsApp 2.26.47.82
  (`~/workspace/whatsapp-apk/REA-STICKER-SOUND.md`).
- Klien protokolnya adalah Baileys (Node.js) yang dibundel jadi satu file
  (`js/`, dibundel CI dengan esbuild) dan dijalankan aplikasi dengan runtime
  Node.js ARM64 dari paket Termux (diunduh CI, tidak di-commit).
- Media di-encode aplikasi sendiri dengan API Android, tanpa FFmpeg:
  video dipotong 15 detik (remux), frame di-decode (MediaCodec) dan dirakit
  jadi WebP animasi (tiap frame VP8 keyframe -> ANMF, diverifikasi decode
  dengan libwebp), audio di-decode lalu di-encode Opus (MediaCodec) dan
  dibungkus Ogg (muxer Kotlin, diverifikasi decode dengan FFmpeg).
- Login: QR atau kode pairing, sesi tersimpan di penyimpanan aplikasi.

> Klien tidak resmi: akun bisa dibatasi atau diblokir WhatsApp. Pakai nomor
> kedua. Peringatan yang sama tampil di layar Tautkan.

## Layar

- **Buat**: pilih video, buat stiker bersuara (maks 15 detik).
- **Stiker Saya**: grid ala pemilih stiker WhatsApp — tiap ubin ada lencana
  speaker di sudut, ketuk untuk kirim (dengan suara) ke chat tujuan.
  Tahan ubin untuk hapus. Chat tujuan dipilih dari nomor HP, grup, atau
  chat terakhir.
- **Tautkan**: QR / kode pairing, status sesi, putuskan tautan.

## Build & rilis (GitHub Actions)

Build lokal manual tidak dipakai; GitHub Actions yang build (lebih cepat).

1. Push ke `main` -> workflow `.github/workflows/build.yml` jalan:
   `setup-java 17` + SDK Android bawaan runner (lisensi non-interaktif),
   `setup-node 24`, bundel driver JS (`js/` -> `dist/driver.cjs`),
   unduh runtime Node.js ARM64 dari Termux (versi dipin, diverifikasi
   `readelf`), `./gradlew assembleRelease`, upload APK, auto-release
   `v1.0.<run_number>` dengan `softprops/action-gh-release`.
2. Repo baru butuh 4 secret sebelum run pertama bisa hijau
   (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) —
   nilainya boleh sama dengan yang dipakai sticker-maker.
3. Link rilis langsung APK dikirim ke chat utama setelah rilis terbit.

File yang dihasilkan CI dan TIDAK di-commit: `app/src/main/assets/node/`
(driver.cjs, bin/node, lib/*.so), `js/node_modules/`, `js/dist/`.

## Batasan yang diketahui

- Belum dites di HP: tidak ada perangkat ARM64 di VM ini, dan sandbox
  memblokir WebSocket TLS ke WhatsApp, jadi jabat tangan link pertama
  belum pernah jalan sampai QR. Yang sudah diverifikasi: bundel driver
  termuat dan jalan (mode `link-qr` melempar 408 lalu retry dengan benar,
  mode `send` tanpa sesi gagal bersih), perakitan WebP animasi (decode
  libwebp, 3 frame, warna benar), muxer Ogg/Opus (decode FFmpeg, CRC
  halaman valid, round-trip paket identik), runtime Node ARM64 (ELF
  aarch64, closure lib lengkap 94 MB, 11 file).
- Video tanpa track audio ditolak (stiker bersuara butuh suara).
- HP tanpa encoder Opus (`audio/opus`) tidak bisa bikin suara.
- Frame di-crop tengah mengisi 512x512 (bukan padding transparan): VP8
  lossy tidak punya kanal alpha, padding akan jadi hitam.
- Ukuran APK besar (~100 MB, sebagian besar runtime Node 94 MB).
