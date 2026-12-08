# js/ — WhatsApp driver (Node.js, Baileys)

The Android app cannot speak the WhatsApp protocol itself, so it runs this
driver with an embedded Node.js runtime (Termux arm64 binary, downloaded by
CI — see `.github/workflows/build.yml`). The driver only links the account
and sends: the app encodes the video to animated WebP + Opus itself, so no
FFmpeg is needed on the device.

- `driver.js` — CLI entry: `link-qr`, `link-pairing`, `send`, `groups`,
  `status`. stdout carries only JSON lines; all other logs go to stderr.
- `driver-src/` — vendored modules from
  [whatsapp-sound-sticker-bot](https://github.com/DavidRamirez206/whatsapp-sound-sticker-bot)
  (MIT): `connection.js` (modified: QR/pairing code delivered via callbacks
  instead of ASCII art), `send.js` (modified: waveform is passed in,
  precomputed by the app — no FFmpeg call), plus unchanged
  `sticker-audio-patch.js`, `protobuf.js`, `retry.js`, `logger.js`,
  `ttl-cache.js`. See the header comments in the original bot repo; the
  sound-sticker mechanism is a regular `StickerMessage` carrying a complete
  `AudioMessage` in protobuf field 26 (tag 210).
- `bundle-driver.js` — esbuild bundles everything into `dist/driver.cjs`.

Build (CI does this): `npm ci && npm run bundle`, then copy
`dist/driver.cjs` to `app/src/main/assets/node/driver.cjs`.
