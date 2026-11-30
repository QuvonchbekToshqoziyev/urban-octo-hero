# Hero Lite (`com.quvonchbek.herolite`)

A lightweight, mobile-only Android companion app for New Uzbekistan University students with a clean 3-page layout:

1. **Scan** — CameraX 1080p QR scanner (`1x–10x` zoom, pinch-to-zoom, projector dim mode, flashlight) with **multi-account batch attendance** (`With me:` friend roster chips).
2. **Calendar** — Weekly class timetable (Mon–Fri), official NewUU 2026–2027 academic calendar milestones, morning alarm shortcut, and Google Calendar export.
3. **Subjects** — Enrolled subjects, grades summary, and a **Hero-style Attendance Timeline** per subject showing every session's **Present**, **Late**, and **Absent** status in chronological order.

## Privacy & Architecture
- **No hardcoded credentials or personal data** — sign in with your own `@newuu.uz` Hero Study account on first launch.
- **No Telegram integration** — 100% standalone mobile app talking directly to Hero Study & `newuu.uz`.
- **Friend accounts are QR-Scan Only** — classmates added to your batch scan roster never mix with your grades, schedule, or attendance history.

## Build
```bash
./gradlew assembleDebug
```
APK output: `app/build/outputs/apk/debug/app-debug.apk`
