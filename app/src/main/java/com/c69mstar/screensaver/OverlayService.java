package com.c69mstar.screensaver;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.io.File;

/**
 * Keeps Boox's standby image equal to the page currently on screen.
 *
 * <p>Boox runs its doze dream above every window an app can create, so an ordinary overlay cannot cover it.
 * Instead Onyx accepts a public broadcast ({@code onyx.action.SCREENSAVER}, type 16) that points the dream at an
 * image file, which Boox copies into {@code Pictures/}. Setting a <em>new</em> file at sleep time is too late,
 * because the dream reads the standby image when it starts. So the app rewrites the existing Pictures file in
 * place; the dream opens the same path and therefore sees the fresh pixels immediately, with no one-sleep lag.</p>
 *
 * <p>The accessibility service is used for its screenshot permission only; no text is read and no window is added
 * in capture mode.</p>
 */
public class OverlayService extends AccessibilityService {
    private static final String ACTION_DREAM_REFRESH = "onyx_dream_refresh";
    private static final String ACTION_DISPLAY_CHANGED = "onyx.action.DISPLAY_CHANGED_STATE";
    private static final String ACTION_GOING_TO_SLEEP = "com.onyx.action.ONYX_SYSTEM_GOING_TO_SLEEP";
    private static final int DISPLAY_ON = 2;
    /** Wait this long after the page stops changing before screenshotting, so one page turn = one shot. */
    private static final long SETTLE_MS = 700L;
    /** Ceiling on how often the sleep image is refreshed while the screen is on. */
    private static final long MIN_INTERVAL_MS = 1500L;

    private static volatile OverlayService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread workerThread;
    private Handler worker;
    private WindowManager windowManager;

    private View view;
    private Bitmap shown;
    private Bitmap pending;
    private boolean waitingForDisplay;
    private PowerManager.WakeLock wakeLock;
    private Runnable screenOffRunnable;
    private Runnable refreshRunnable;
    private long lastPublishMs;
    private boolean capturedThisSleep;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) onScreenOff();
            else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) onScreenOn();
        }
    };

    private final BroadcastReceiver displayReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_DISPLAY_CHANGED.equals(intent.getAction())) return;
            int state = intent.getIntExtra("state", -1);
            if (state == DISPLAY_ON && waitingForDisplay) {
                Prefs.log(OverlayService.this, "Onyx display on; placing the overlay");
                showPending();
            }
        }
    };

    /** Fires while the page is still on screen, just before Boox takes its own snapshot. */
    private final BroadcastReceiver sleepReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ACTION_GOING_TO_SLEEP.equals(intent.getAction())) capturePage();
        }
    };

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        workerThread = new HandlerThread("overlay-render");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());

        IntentFilter screen = new IntentFilter();
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        screen.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiverCompat(screenReceiver, screen, false);

        IntentFilter display = new IntentFilter(ACTION_DISPLAY_CHANGED);
        registerReceiverCompat(displayReceiver, display, true);

        IntentFilter sleep = new IntentFilter(ACTION_GOING_TO_SLEEP);
        registerReceiverCompat(sleepReceiver, sleep, true);

        Prefs.log(this, "Overlay service connected");
        if (!ScreensaverUtils.interactive(this)) {
            // Enabled or restarted while the tablet is already asleep.
            main.postDelayed(this::onScreenOff, 800);
        }
    }

    private void registerReceiverCompat(BroadcastReceiver receiver, IntentFilter filter, boolean exported) {
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, exported ? Context.RECEIVER_EXPORTED : Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        cancelScheduled();
        removeOverlay();
        recycle();
        try {
            unregisterReceiver(screenReceiver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(displayReceiver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(sleepReceiver);
        } catch (Exception ignored) {
        }
        if (workerThread != null) workerThread.quitSafely();
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        cancelScheduled();
        removeOverlay();
        recycle();
        return super.onUnbind(intent);
    }

    /**
     * Page turns and app switches emit accessibility events; on e-ink that is the only reliable hint that what is
     * on the panel changed. Each one (debounced) stages a fresh sleep image, so the next sleep already shows it.
     */
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (!Prefs.active(this) || !Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_VIEW_SCROLLED
                && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        if (!ScreensaverUtils.interactive(this)) return;
        scheduleRefresh(0L);
    }

    /** Debounces a burst of events, then refreshes Boox's sleep image once the page has settled. */
    private void scheduleRefresh(long extraDelayMs) {
        if (refreshRunnable != null) main.removeCallbacks(refreshRunnable);
        refreshRunnable = () -> {
            refreshRunnable = null;
            if (!Prefs.active(this) || !Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) return;
            if (!ScreensaverUtils.interactive(this)) return;
            long now = System.currentTimeMillis();
            if (now - lastPublishMs < MIN_INTERVAL_MS) return;
            lastPublishMs = now;
            captureNow(this::publishCapture);
        };
        main.postDelayed(refreshRunnable, SETTLE_MS + extraDelayMs);
    }

    @Override
    public void onInterrupt() {
    }

    private void onScreenOff() {
        if (!Prefs.active(this)) return;
        // Capture mode already handed the image to Boox at the going-to-sleep broadcast. Doing anything here
        // would broadcast a second time while the panel is lit, which is what made Onyx show its
        // "Screensaver applied" hint. Only the window overlay needs work after screen-off.
        if (!Prefs.MODE_OVERLAY.equals(Prefs.mode(this))) return;
        if (!Prefs.sourceFile(this).isFile()) return;
        cancelScheduled();
        long delay = Math.max(200L, Prefs.delayMs(this));
        Prefs.log(this, "Screen off; overlay in " + delay + " ms");
        screenOffRunnable = this::startOverlay;
        main.postDelayed(screenOffRunnable, delay);
    }

    /**
     * One screenshot at the going-to-sleep broadcast, while the page is still visible. Normally the page-change
     * refresh already staged this page; this covers content that changed without an accessibility event (for
     * example the very first screen after opening an app).
     */
    private void capturePage() {
        if (!Prefs.active(this) || !Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) return;
        if (capturedThisSleep) return;
        capturedThisSleep = true;
        captureNow(this::publishCapture);
    }

    /**
     * Captures the page. Android 11+ lets an accessibility service take a screenshot without MediaProjection
     * consent (declared with canTakeScreenshot in the service metadata); root is only a fallback.
     */
    private void captureNow(Runnable after) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(ScreenshotResult screenshot) {
                        worker.post(() -> {
                            saveScreenshot(screenshot);
                            if (after != null) main.post(after);
                        });
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        Prefs.log(OverlayService.this,
                                "Accessibility screenshot failed (" + errorCode + "); trying root");
                        captureWithRoot(after);
                    }
                });
                return;
            } catch (Throwable t) {
                Prefs.log(this, "takeScreenshot unavailable: " + t.getMessage());
            }
        }
        captureWithRoot(after);
    }

    private void saveScreenshot(ScreenshotResult screenshot) {
        HardwareBuffer buffer = screenshot.getHardwareBuffer();
        try {
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
            if (hardware == null) throw new IllegalStateException("empty screenshot");
            Bitmap copy = hardware.copy(Bitmap.Config.ARGB_8888, false);
            ImagePrep.writePng(copy, Prefs.captureFile(this));
            copy.recycle();
            Prefs.log(this, "Captured the page with the accessibility service");
        } catch (Throwable t) {
            Prefs.log(this, "Screenshot could not be saved: " + t.getMessage());
        } finally {
            try {
                buffer.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void captureWithRoot(Runnable after) {
        worker.post(() -> {
            boolean ok = Capture.grab(Prefs.captureFile(this));
            Prefs.log(this, ok ? "Page captured with root" : "No page capture available");
            if (after != null) main.post(after);
        });
    }

    private void captureThen(Runnable after) {
        if (Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) captureNow(after);
        else if (after != null) after.run();
    }

    private void startOverlay() {
        if (ScreensaverUtils.interactive(this)) return;
        if (Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) return;
        holdWakeLock();
        worker.post(() -> {
            Bitmap prepared = buildOverlay();
            main.post(() -> {
                if (prepared == null) {
                    Prefs.log(this, "No overlay PNG to draw");
                    return;
                }
                if (ScreensaverUtils.interactive(this)) {
                    prepared.recycle();
                    return;
                }
                pending = prepared;
                waitingForDisplay = true;
                sendBroadcast(new Intent(ACTION_DREAM_REFRESH));
                Prefs.log(this, "Asked Onyx's dream to refresh the display");
                // Some firmware may not send the display-state broadcast. Place it anyway and ask once more.
                main.postDelayed(() -> {
                    if (waitingForDisplay) {
                        Prefs.log(this, "No display-state reply; placing the overlay anyway");
                        showPending();
                        sendBroadcast(new Intent(ACTION_DREAM_REFRESH));
                    }
                }, 2200);
            });
        });
    }

    /**
     * Composes the page with the PNG and writes it over Boox's current sleep image in Pictures. Called after a
     * page change and at the last sleep moment, so the dream reads fresh pixels from the same path.
     */
    private void publishCapture() {
        holdWakeLock();
        worker.post(() -> {
            Bitmap prepared = buildOverlay();
            if (prepared == null) {
                Prefs.log(this, "No page to give Boox's sleep screen");
                return;
            }
            boolean ok = OnyxImage.apply(this, prepared);
            prepared.recycle();
            if (!ok) {
                Prefs.log(this, "Boox's sleep screen refused the image");
                return;
            }
            Prefs.log(this, "Gave the page + PNG to Boox's sleep screen");
        });
    }

    private Bitmap buildOverlay() {
        try {
            Point size = ScreensaverUtils.panelSize(this);
            boolean cover = Prefs.FIT_COVER.equals(Prefs.fit(this));
            if (Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) {
                Bitmap composite = composeCapture(size.x, size.y, cover);
                if (composite != null) {
                    Prefs.log(this, "Composed page + PNG " + composite.getWidth() + "x" + composite.getHeight());
                    return composite;
                }
                Prefs.log(this, "No captured page yet; drawing the PNG alone");
            }
            Bitmap bitmap = ImagePrep.render(this, size.x, size.y, cover, false);
            if (bitmap != null) {
                Prefs.log(this, "Rendered overlay " + bitmap.getWidth() + "x" + bitmap.getHeight());
            }
            return bitmap;
        } catch (Throwable t) {
            Prefs.log(this, "Rendering failed: " + t.getMessage());
            return null;
        }
    }

    /**
     * An opaque sheet: the captured page, scaled to fill the panel, with the chosen PNG on top. Because it is
     * opaque, nothing Boox draws behind it - wallpaper, lock mark, clock, bottom bar - can show through.
     */
    private Bitmap composeCapture(int width, int height, boolean cover) {
        File file = Prefs.captureFile(this);
        if (!file.isFile() || file.length() == 0) return null;
        // Only use a page that was grabbed for this sleep, never yesterday's page.
        if (System.currentTimeMillis() - file.lastModified() > 20000L) {
            Prefs.log(this, "The stored page is old; drawing the PNG alone");
            return null;
        }
        Bitmap page = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            page = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
            if (page == null) return null;

            Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            canvas.drawColor(android.graphics.Color.WHITE);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            paint.setFilterBitmap(true);
            canvas.drawBitmap(page, centerCrop(page, width, height), new Rect(0, 0, width, height), paint);

            Bitmap art = ImagePrep.render(this, width, height, cover, false);
            if (art != null) {
                canvas.drawBitmap(art, 0, 0, paint);
                art.recycle();
            }
            return out;
        } catch (Throwable t) {
            Prefs.log(this, "Composition failed: " + t.getMessage());
            return null;
        } finally {
            if (page != null) page.recycle();
        }
    }

    /** The part of {@code source} that fills a {@code width x height} sheet without distortion. */
    private static Rect centerCrop(Bitmap source, int width, int height) {
        float scale = Math.max((float) width / source.getWidth(), (float) height / source.getHeight());
        float cropW = width / scale;
        float cropH = height / scale;
        float left = (source.getWidth() - cropW) / 2f;
        float top = (source.getHeight() - cropH) / 2f;
        return new Rect(Math.round(left), Math.round(top),
                Math.round(left + cropW), Math.round(top + cropH));
    }

    private void showPending() {
        Bitmap next = pending;
        if (next == null) return;
        waitingForDisplay = false;
        pending = null;
        if (view != null) return;
        if (ScreensaverUtils.interactive(this)) {
            next.recycle();
            return;
        }
        try {
            OverlayView overlayView = new OverlayView(this);
            overlayView.bitmap = next;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            lp.setTitle("Transparent Screensaver overlay");
            windowManager.addView(overlayView, lp);
            view = overlayView;
            shown = next;
            Prefs.log(this, "Overlay is on screen");
        } catch (Throwable t) {
            Prefs.log(this, "Overlay refused: " + t.getMessage());
            next.recycle();
        }
    }

    private void onScreenOn() {
        waitingForDisplay = false;
        capturedThisSleep = false;
        cancelScheduled();
        removeOverlay();
        recycle();
        releaseWakeLock();
        Prefs.log(this, "Screen on; overlay removed");
        // The page restored on wake is what the next sleep should show.
        if (Prefs.active(this) && Prefs.MODE_CAPTURE.equals(Prefs.mode(this))) {
            scheduleRefresh(1200L);
        }
    }

    private void cancelScheduled() {
        if (screenOffRunnable != null) {
            main.removeCallbacks(screenOffRunnable);
            screenOffRunnable = null;
        }
        if (refreshRunnable != null) {
            main.removeCallbacks(refreshRunnable);
            refreshRunnable = null;
        }
        main.removeCallbacksAndMessages(null);
    }

    private void removeOverlay() {
        if (view != null) {
            try {
                windowManager.removeView(view);
            } catch (Exception ignored) {
            }
            view = null;
        }
    }

    private void recycle() {
        if (pending != null) {
            pending.recycle();
            pending = null;
        }
        if (shown != null) {
            shown.recycle();
            shown = null;
        }
    }

    private void holdWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transparent-screensaver:overlay");
                wakeLock.setReferenceCounted(false);
            }
            wakeLock.acquire(7000L);
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
    }

    private static class OverlayView extends View {
        Bitmap bitmap;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        OverlayView(Context context) {
            super(context);
            setBackgroundColor(android.graphics.Color.TRANSPARENT);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Bitmap b = bitmap;
            if (b == null || b.isRecycled()) return;
            paint.setFilterBitmap(true);
            canvas.drawBitmap(b, null, new RectF(0, 0, getWidth(), getHeight()), paint);
        }
    }

    // ---------- Calls from the activity ----------

    public static void reload(Context c) {
        OverlayService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            if (Prefs.active(s) && Prefs.MODE_OVERLAY.equals(Prefs.mode(s))) {
                s.startOverlay();
            } else {
                s.removeOverlay();
                s.recycle();
            }
        });
    }

    public static boolean connected() {
        return instance != null;
    }

    /** Shows the picture for a few seconds while the screen is on, to check alpha and placement. */
    public static boolean showTest(Context c, long millis) {
        OverlayService s = instance;
        if (s == null) return false;
        s.main.post(() -> {
            if (!ScreensaverUtils.interactive(s)) return;
            s.removeOverlay();
            s.recycle();
            s.captureThen(() -> s.worker.post(() -> {
                Bitmap b = s.buildOverlay();
                s.main.post(() -> {
                    if (b == null || !ScreensaverUtils.interactive(s)) {
                        if (b != null) b.recycle();
                        return;
                    }
                    s.pending = b;
                    s.showTestNow();
                    s.main.postDelayed(() -> {
                        s.removeOverlay();
                        s.recycle();
                    }, millis);
                });
            }));
        });
        return true;
    }

    private void showTestNow() {
        // showPending refuses when the screen is interactive, so place it here directly.
        Bitmap next = pending;
        if (next == null) return;
        pending = null;
        try {
            OverlayView overlayView = new OverlayView(this);
            overlayView.bitmap = next;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            lp.setTitle("Transparent Screensaver test");
            windowManager.addView(overlayView, lp);
            view = overlayView;
            shown = next;
        } catch (Throwable t) {
            next.recycle();
        }
    }
}
