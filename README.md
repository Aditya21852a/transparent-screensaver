# Transparent Screensaver for Onyx Boox C69 M Star

Keeps the page you were reading on the e-ink panel when the tablet sleeps, with your own PNG drawn over it — and
without Boox's lock mark or clock. No root is needed.

## What it does

Boox's own **Transparent** screensaver style shows a snapshot of the page plus a lock icon and clock. On the
C69 M Star that dream window sits above every window a normal app can create, so an overlay cannot cover it.
This app instead replaces the image the dream itself displays.

Capture mode:

1. An accessibility service takes a screenshot at the `com.onyx.action.ONYX_SYSTEM_GOING_TO_SLEEP` broadcast,
   while the page is still visible.
2. The screenshot is composited with the chosen PNG at the panel size (758 × 1024).
3. The composite is written to `Downloads` under a **new** filename each sleep, because Boox copies the image
   when it receives the broadcast. The previous file is deleted right afterwards, so only one image remains.
   Old timestamped images are also deleted when the app opens.
4. The app broadcasts `onyx.action.SCREENSAVER` with `type = 16` (screensaver), the file path and
   `show_result_hint = false`.
5. Boox's dream draws that file, so the panel keeps the exact page with the PNG on top.

This happens exactly once per sleep. There is no polling while you read, so battery use stays tiny.

The broadcast is the same public interface used by the official Onyx SDK
(`ScreenResourceManager.setScreensaver`) and by third-party screensaver apps.

## Requirements

- Onyx Boox C69 M Star (Android 11 / API 30). Other Boox models with the same `onyx.action.SCREENSAVER`
  receiver should work too.
- The **Transparent Screensaver overlay** accessibility service enabled (used only for `takeScreenshot`).
- No root, no screen lock / PIN, no unlocked bootloader requirement.

## Modes

- **Capture the page (recommended)** — described above. Needs the accessibility service.
- **Boox sticker** — rewrites the PNG that Boox's Transparent style reads from `Pictures/Sticker/`. Needs photo
  access, and Boox must already have a sticker chosen.
- **Overlay** — draws an accessibility window over the dream. Kept for firmware where the dream is below the
  overlay; it does not work on the C69 M Star because the dream's layer is higher.

## Usage

1. Install `TransparentScreensaver-5.3.apk`.
2. Open the app and pick your PNG.
3. Choose **Capture the page**, then enable the accessibility service if asked.
4. Turn **Screensaver active** on.
5. Press the power button. The next sleep screen is the captured page with your PNG.

The log at the bottom of the app shows each step (`Captured the page…`, `Gave the page + PNG to Boox's sleep
screen`).

If a sleep screen does not update, open the app once and check that the service is still enabled; Android can
disable accessibility services after a reboot.

## Building

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
powershell -ExecutionPolicy Bypass -File tools\package.ps1 -Out ..\TransparentScreensaver-5.3.apk
```

`tools\package.ps1` builds the debug APK, restores the `android:canTakeScreenshot` and
`android:isAccessibilityTool` attributes that AAPT2 drops from `res/xml/overlay_service.xml`, then zipaligns and
signs the result with the debug keystore.

## Source layout

- `OverlayService.java` — capture, compose, and the sleep/wake broadcasts.
- `OnyxImage.java` — writes the composite to Downloads and sends `onyx.action.SCREENSAVER`.
- `MainActivity.java` — picker, mode selection, status and log.
- `StickerManager.java` — alternative Boox-sticker route.
- `Capture.java` — optional root `screencap` fallback.
