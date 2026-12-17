# Bravia Smart Connect — Ultimate Edition

Android remote for Sony BRAVIA TVs: Wi-Fi control (Sony REST/IRCC), PIN or Pre-Shared Key pairing, auto-reconnect, wake-on-LAN, touchpad, phone keyboard, live channel info, and built-in IR blaster support.

## Download
**[Download BraviaSmartConnect.apk](../../releases/latest/download/BraviaSmartConnect.apk)** — open it on your Android phone and allow "Install unknown apps" when asked.

## TV setup
1. Phone and TV on the same Wi-Fi.
2. TV: Settings → Network → Home network → IP control → Authentication "Normal and Pre-Shared Key", Remote start ON.
3. In the app: Find my TV → pick it → enter the PIN shown on the TV.

## Limitations
- Live TV shows channel/status info, not the video picture.
- Touchpad moves focus (Sony has no free pointer).
- Bluetooth and non-Sony Android/Google TVs are detected only.
- Generic USB IR blasters are listed but not driven.

## Build
GitHub Actions builds the APK on every push (`.github/workflows/android-apk.yml`).
