# Vayu

Personal voice & screen automation Android assistant built with Kotlin, Jetpack Compose, OpenGL ES 3.0, Room, and Gemini Live.

## Play Store Heavy-Permissions Note
This build is intended for personal / sideloaded use and requests sensitive Android permissions (`BIND_ACCESSIBILITY_SERVICE`, `SYSTEM_ALERT_WINDOW`, `RECORD_AUDIO`, `CALL_PHONE`, `READ_SMS`, `SEND_SMS`, `READ_CALL_LOG`, `READ_CONTACTS`, `PACKAGE_USAGE_STATS`, `WRITE_SETTINGS`, `com.termux.permission.RUN_COMMAND`, `BIND_NOTIFICATION_LISTENER_SERVICE`). Before publishing to Google Play, remove or gate permissions that are not strictly required for the approved Play Store listing, and keep Accessibility Service disclosures prominent.

## Optional Phone Setup
- **Termux:** Install Termux (`com.termux`), grant *Run commands in Termux*, and add `allow-external-apps = true` to `~/.termux/termux.properties` followed by `termux-reload-settings`.
- **Vayu Keyboard (IME):** Enable and select Vayu in *Android Settings → Languages & Input* for headless typing fallback.
- **Shizuku:** Optional for elevated ADB-style commands; requires `moe.shizuku.privileged.api` running on-device.
- **Local OCR / QR:** Currently uses the Accessibility UI tree text because ML Kit dependencies are not bundled in Gradle.
- **GitHub Build Loop:** Save a Personal Access Token inside *Pro Tools & Checklist* (stored encrypted via Android Keystore).
