package com.c69mstar.screensaver;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;

/**
 * Sets Boox's own standby image through the public Onyx broadcast.
 *
 * <p>Onyx's system process listens for {@code onyx.action.SCREENSAVER} with {@code type = 16} (screensaver), a
 * {@code file} path and {@code show_result_hint}. This is the same mechanism the Onyx SDK's
 * {@code ScreenResourceManager.setScreensaver} uses, and it needs no root and no window. The dream reads the
 * picture from shared storage, so the composite is written to Downloads first.</p>
 *
 * <p>Boox copies the image when it receives the broadcast, so every sleep writes a brand-new filename; reusing
 * one name makes the dream keep showing its old copy. The previous file is deleted right after the broadcast, so
 * Downloads still holds only one image.</p>
 */
public final class OnyxImage {
    private static final String ACTION_SCREENSAVER = "onyx.action.SCREENSAVER";
    private static final int TYPE_SCREENSAVER = 16;
    private static final String PREFIX = "transparent-sleep-";
    private static final String DOWNLOAD_PATH = "/storage/emulated/0/Download/";

    private OnyxImage() {}

    /** Saves {@code bitmap} to Downloads and points Boox's sleep screen at it. Blocking; call from a worker. */
    public static boolean apply(Context c, Bitmap bitmap) {
        try {
            String name = PREFIX + System.currentTimeMillis() + ".png";
            Uri row = save(c, bitmap, name);
            if (row == null) return false;

            Intent intent = new Intent(ACTION_SCREENSAVER);
            intent.putExtra("type", TYPE_SCREENSAVER);
            intent.putExtra("file", DOWNLOAD_PATH + name);
            // Onyx shows its own "Screensaver applied" hint unless this is false. Some firmware ignores it.
            intent.putExtra("show_result_hint", false);
            c.sendBroadcast(intent);
            Prefs.log(c, "Boox sleep image: " + DOWNLOAD_PATH + name);

            // The new file is the one just broadcast, so everything older can go.
            deleteOthers(c, row);
            return true;
        } catch (Throwable t) {
            Prefs.log(c, "Could not set Boox's sleep image: " + t.getMessage());
            return false;
        }
    }

    /** Removes every sleep image except the newest, e.g. the timestamped pile older versions left behind. */
    public static void cleanup(Context c) {
        try {
            Uri keep = newest(c);
            deleteOthers(c, keep);
            Prefs.log(c, "Removed older sleep images");
        } catch (Throwable ignored) {
        }
    }

    private static Uri save(Context c, Bitmap bitmap, String name) throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            Prefs.log(c, "This Android version has no shared Downloads collection");
            return null;
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri row = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (row == null) throw new IllegalStateException("Downloads refused the image");

        boolean ok = false;
        try (OutputStream out = c.getContentResolver().openOutputStream(row, "wt")) {
            if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("PNG encoding failed");
            }
            out.flush();
            ok = true;
        } finally {
            if (!ok) {
                try {
                    c.getContentResolver().delete(row, null, null);
                } catch (Throwable ignored) {
                }
            }
        }

        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        c.getContentResolver().update(row, done, null, null);
        return row;
    }

    /** Query for every image this app wrote, regardless of which version named it. */
    private static Cursor querySleepImages(Context c) {
        return c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                new String[]{PREFIX + "%"},
                MediaStore.MediaColumns._ID + " DESC");
    }

    private static Uri newest(Context c) {
        try (Cursor cursor = querySleepImages(c)) {
            if (cursor != null && cursor.moveToFirst()) {
                return row(cursor.getLong(0));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void deleteOthers(Context c, Uri keep) {
        try (Cursor cursor = querySleepImages(c)) {
            while (cursor != null && cursor.moveToNext()) {
                Uri row = row(cursor.getLong(0));
                if (row.equals(keep)) continue;
                try {
                    c.getContentResolver().delete(row, null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Uri row(long id) {
        return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.toString(id));
    }
}
