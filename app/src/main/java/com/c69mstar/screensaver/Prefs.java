package com.c69mstar.screensaver;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.File;

/** One small preferences file for everything the app remembers. */
public final class Prefs {
    public static final String MODE_OVERLAY = "overlay";
    public static final String MODE_STICKER = "sticker";
    public static final String MODE_CAPTURE = "capture";
    public static final String FIT_CONTAIN = "contain";
    public static final String FIT_COVER = "cover";

    private static final String FILE = "transparent_screensaver";

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean active(Context c) {
        return sp(c).getBoolean("active", false);
    }

    public static void setActive(Context c, boolean value) {
        sp(c).edit().putBoolean("active", value).apply();
    }

    public static String mode(Context c) {
        return sp(c).getString("mode", MODE_CAPTURE);
    }

    public static void setMode(Context c, String mode) {
        sp(c).edit().putString("mode", mode).apply();
    }

    public static String fit(Context c) {
        return sp(c).getString("fit", FIT_CONTAIN);
    }

    public static void setFit(Context c, String fit) {
        sp(c).edit().putString("fit", fit).apply();
    }

    /** Keep the art inside the square Boox keeps when the tablet sleeps on its side (sticker mode). */
    public static boolean safeArea(Context c) {
        return sp(c).getBoolean("safe_area", true);
    }

    public static void setSafeArea(Context c, boolean value) {
        sp(c).edit().putBoolean("safe_area", value).apply();
    }

    public static long delayMs(Context c) {
        return sp(c).getLong("delay_ms", 1500L);
    }

    public static void setDelayMs(Context c, long value) {
        sp(c).edit().putLong("delay_ms", value).apply();
    }

    public static Uri stickerUri(Context c) {
        String s = sp(c).getString("sticker_uri", null);
        return s == null ? null : Uri.parse(s);
    }

    public static void setStickerUri(Context c, Uri uri) {
        sp(c).edit().putString("sticker_uri", uri == null ? null : uri.toString()).apply();
    }

    public static boolean stickerBackupValid(Context c) {
        return sp(c).getBoolean("sticker_backup_valid", false);
    }

    public static void setStickerBackupValid(Context c, boolean value) {
        sp(c).edit().putBoolean("sticker_backup_valid", value).apply();
    }

    public static String lastLog(Context c) {
        return sp(c).getString("last_log", "");
    }

    public static void log(Context c, String text) {
        String stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        String old = sp(c).getString("last_log", "");
        String both = stamp + "  " + text + (old.isEmpty() ? "" : "\n" + old);
        if (both.length() > 6000) both = both.substring(0, 6000);
        sp(c).edit().putString("last_log", both).apply();
    }

    public static File sourceFile(Context c) {
        return new File(c.getFilesDir(), "source.png");
    }

    /** The pre-rendered overlay for the current panel, at the panel's own pixel size. */
    public static File overlayFile(Context c) {
        return new File(c.getFilesDir(), "overlay.png");
    }

    /** Boox's own sticker, kept aside before the first overwrite. */
    public static File stickerBackup(Context c) {
        return new File(c.getFilesDir(), "sticker-backup.png");
    }

    /** The last page captured with root, used by the capture mode. */
    public static File captureFile(Context c) {
        return new File(c.getFilesDir(), "page-capture.png");
    }

    /** Bytes waiting for the one system write-consent dialog. */
    public static File pendingSticker(Context c) {
        return new File(c.getFilesDir(), "pending-sticker.png");
    }
}
