# Paas — bina internet, paas walon se baat

Bluetooth chat, file transfer and **voice calls** between two paired
phones with **no internet** — for the university, hostel, or anywhere
the network dies. Paas is its own app, separate from WhatsApp and from
[ChatFast](https://github.com/hassanrafiquechattha/chatfast): no
servers, no accounts, no phone numbers. Paired devices are your
contacts; when one is near, call or message it, end-to-end encrypted.

## Use

1. Install the APK on both phones (allow "install unknown apps").
2. Pair the phones in Android Bluetooth settings first.
3. Open Paas on both. One taps **Wait for connection**,
   the other finds the phone under **Paired contacts** and taps
   **Msg** or **Call**. **Scan** marks contacts in range "paas hai".
4. Compare the **safety number** aloud — both phones must show the same.
5. Chat, tap **File** to send any file, or **Call** for a voice call
   (incoming calls show Accept/Reject; in-call has timer, Mute, End).
   Received files land in the app's external files folder.

## Security

- Fresh ephemeral ECDH keys (secp256r1) every session, HKDF-SHA256,
  AES-256-GCM per message with a random IV. Nothing is stored.
- Authentication = Bluetooth pairing + comparing the safety number.
  Skip the comparison and a man-in-the-middle is possible in theory.
- Debug-signed APK (self-signed key), not a Play Store build.

## Honest limits

- Bluetooth Classic range: roughly 10 m, walls hurt. Speed is slow
  (tens of KB/s) — documents and photos fine, big videos painful.
- Call audio is IMA-ADPCM 16 kHz (64 kbps) inside the same encrypted
  channel, ~140 ms jitter buffer, echo cancellation where supported.
  Real call quality is unverified until two physical phones test it;
  compile + signing checks only so far.
- Both phones need this app; no iPhone version.
- Verified by compile + APK signing checks only; first real test is
  two physical phones.
- minSdk 26 (Android 8+), targetSdk 34.

## Build

`bash build.sh` — manual aapt2/javac/d8/zipalign/apksigner pipeline,
no Gradle. Needs JDK 17 + Android platform 34 + build-tools 34 in
`~/workspace/android-sdk` (or set `ANDROID_SDK`).
