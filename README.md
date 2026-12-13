# Transparent Screensaver for Onyx Boox C69 M Star

Keeps the page you were reading on the e-ink panel when the tablet sleeps, with your own PNG drawn over it — and
without Boox's lock mark or clock. No root is needed.

## What it does

Boox's own **Transparent** screensaver style shows a snapshot of the page plus a lock icon and clock. On the
C69 M Star that dream window sits above every window a normal app can create, so an overlay cannot cover it.
This app instead replaces the image the dream itself displays.

Capture mode:

1. Whenever the page changes (a page turn, a scroll, an app switch) the accessibility service waits for the
   page to settle, then takes one screenshot while it is still visible.
2. The screenshot is composited with the chosen PNG at the panel size (758 × 1024).
3. On first use Boox copies that image into `/storage/emulated/0/Pictures/transparent-sleep-*.png`. From then
   on the app rewrites **that same file in place** on every refresh, so only **one** image ever exists.
4. Because the image is staged before the tablet sleeps, the dream already shows the current page — there is no
   one-sleep delay.
5. Older `transparent-sleep-*` copies are deleted; files with any other name are never touched.

Each refresh is one screenshot plus one PNG encode, only after the page has been still for a moment; a
`1.5 s` floor prevents bursts while flipping quickly. Nothing runs while the screen is off: no timers, no
polling, no wake-ups during sleep.

The broadcast that creates the first image is the same public interface used by the official Onyx SDK
(`ScreenResourceManager.setScreensaver`) and by third-party screensaver apps.

## Requirements

- Onyx Boox C69 M Star (Android 11 / API 30). Other Boox models with the same `onyx.action.SCREENSAVER`
  receiver should work too.
- The **Transparent Screensaver overlay** accessibility service enabled (used only for `takeScreenshot`).
- **All files access** (`MANAGE_EXTERNAL_STORAGE`), so the app can rewrite Boox's image in `Pictures` and remove
  old copies. Only names starting with `transparent-sleep` are ever deleted.
- No root, no screen lock / PIN, no unlocked bootloader requirement.

## Modes

- **Capture the page (recommended)** — described above. Needs the accessibility service.
- **Boox sticker** — rewrites the PNG that Boox's Transparent style reads from `Pictures/Sticker/`. Needs photo
  access, and Boox must already have a sticker chosen.
- **Overlay** — draws an accessibility window over the dream. Kept for firmware where the dream is below the
  overlay; it does not work on the C69 M Star because the dream's layer is higher.

## Usage

1. Install `TransparentScreensaver-5.4.apk`.
2. Open the app and pick your PNG.
3. Choose **Capture the page**, then enable the accessibility service if asked.
4. When asked, allow **All files access** so the app can manage Boox's sleep image in `Pictures`.
5. Turn **Screensaver active** on.
6. Read as usual; press the power button. The sleep screen is the page you were on, with your PNG.

The log at the bottom of the app shows each step (`Captured the page…`, `Updated Boox's sleep image in place`).

If a sleep screen does not update, open the app once and check that the service is still enabled; Android can
disable accessibility services after a reboot.

## Building

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
powershell -ExecutionPolicy Bypass -File tools\package.ps1 -Out ..\TransparentScreensaver-5.4.apk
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
