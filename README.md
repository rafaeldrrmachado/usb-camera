# USB Camera (Android UVC Viewer)

A lightweight Android app for viewing live footage, capturing photos, and recording videos from external **USB-C / OTG UVC cameras** (webcams, endoscopes, microscopes, and capture dongles) on non-rooted Android devices.

Built with Kotlin and [`com.herohan:UVCAndroid`](https://github.com/shiyinghan/UVCAndroid) (`libuvc`) over Android's USB Host API—so it works on phones where Android's standard Camera2 API ignores external USB cameras.

## Features

- **Live USB-C UVC Preview** — Auto-detects UVC cameras on plug-in (including hot-plug/unplug handling and a multi-camera picker), keeps the screen awake, and survives screen rotation without dropping the stream.
- **Fit / Stretch Screen Toggle** — Switch live between **Fit to screen** (preserves the camera's native aspect ratio, e.g., `4:3`) and **Stretch to screen** (full-screen edge-to-edge) via the top-bar toggle button. Preference is saved across launches.
- **Photo Capture** — Saves JPEG snapshots to `Pictures/USBCamera` (`IMG_yyyyMMdd_HHmmss.jpg`) via `MediaStore` so they immediately appear in your device's Gallery.
- **Hardware Cable Button Support** — Listens for UVC hardware snapshot button events (`IButtonCallback`) with 600 ms debounce (plus `KEYCODE_CAMERA` fallback) so clicking the physical button on the camera cable triggers a photo.
- **Video Recording** — Records MP4 video (`Movies/USBCamera/VID_yyyyMMdd_HHmmss.mp4`) with a live `REC MM:SS` timer. Uses the phone microphone if audio permission is granted, or records video-only if declined.
- **Quick Capture Shortcut** — Displays a thumbnail of the latest photo or video in the bottom-left corner and opens it directly in your Gallery/media viewer on tap.

## Requirements

- Android 7.0+ (`minSdk = 24`, `targetSdk = 34`)
- Android device with **USB Host / OTG** support
- Any standard **UVC (USB Video Class)** camera (tested with YUY2 `640×480 @ 30 fps` `VID_1908&PID_2311` cameras)
- Prebuilt native libraries included for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`

## Building from Source

### Prerequisites
- JDK 17
- Android SDK (API 34) — or simply open the folder in **Android Studio**

### Build Debug APK

```bash
# macOS / Linux
./gradlew :app:assembleDebug

# Windows (PowerShell)
.\gradlew.bat :app:assembleDebug
```

The built APK will be output to:
`app/build/outputs/apk/debug/app-debug.apk`

### Install via ADB

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Permissions

- **`CAMERA`** — Required by Android 10+ to open USB Video Class devices through `UsbManager`.
- **`RECORD_AUDIO`** *(optional)* — Used for audio tracks during MP4 video recording. If declined, video-only recording still works.
- **`WRITE_EXTERNAL_STORAGE`** *(Android 7–9 only, `maxSdkVersion = 28`)* — Used for saving captures to public `Pictures/USBCamera` and `Movies/USBCamera` folders on older Android versions (Android 10+ uses Scoped Storage / `MediaStore`).

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/usbcam/viewer/
│   ├── MainActivity.kt          # Live UVC preview, Fit/Stretch toggle, photo/video & cable button
│   └── MediaStoreHelper.kt      # Scoped Storage & legacy Gallery saving + thumbnails
└── res/
    ├── drawable/                # Vector icons & camera HUD controls
    ├── layout/activity_main.xml # Edge-to-edge dark camera viewfinder layout
    ├── values/                  # Colors, strings, Material 3 dark theme
    └── xml/usb_device_filter.xml# UVC USB-attach filter
```

## License

MIT — see [LICENSE](LICENSE).
