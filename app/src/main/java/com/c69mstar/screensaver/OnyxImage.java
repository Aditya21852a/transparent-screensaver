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
 * <p>One fixed file is reused so Downloads never accumulates screenshots.</p>
 */
public final class OnyxImage {
    private static final String ACTION_SCREENSAVER = "onyx.action.SCREENSAVER";
    private static final int TYPE_SCREENSAVER = 16;
    private static final String FILE_NAME = "transparent-sleep.png";
    private static final String LEGACY_PREFIX = "transparent-sleep-";
    private static final String DOWNLOAD_PATH = "/storage/emulated/0/Download/";

    private OnyxImage() {}

    /** Saves {@code bitmap} to Downloads and points Boox's sleep screen at it. Blocking; call from a worker. */
    public static boolean apply(Context c, Bitmap bitmap) {
        try {
            if (!save(c, bitmap)) return false;
            Intent intent = new Intent(ACTION_SCREENSAVER);
            intent.putExtra("type", TYPE_SCREENSAVER);
            intent.putExtra("file", DOWNLOAD_PATH + FILE_NAME);
            // Onyx shows its own "Screensaver applied" hint unless this is false. Some firmware ignores it.
            intent.putExtra("show_result_hint", false);
            c.sendBroadcast(intent);
            Prefs.log(c, "Boox sleep image: " + DOWNLOAD_PATH + FILE_NAME);
            return true;
        } catch (Throwable t) {
            Prefs.log(c, "Could not set Boox's sleep image: " + t.getMessage());
            return false;
        }
    }

    /** Deletes the timestamped files that older versions created, keeping the single reusable image. */
    public static void cleanup(Context c) {
        deleteLegacy(c, findRow(c));
        Prefs.log(c, "Removed older sleep images");
    }

    private static boolean save(Context c, Bitmap bitmap) throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            Prefs.log(c, "This Android version has no shared Downloads collection");
            return false;
        }
        Uri row = findRow(c);
        if (row == null) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            row = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (row == null) throw new IllegalStateException("Downloads refused the image");
        }

        try (OutputStream out = c.getContentResolver().openOutputStream(row, "wt")) {
            if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("PNG encoding failed");
            }
            out.flush();
        }

        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        c.getContentResolver().update(row, done, null, null);

        deleteLegacy(c, row);
        return true;
    }

    /** The single reusable Downloads row, if it is still there. */
    private static Uri findRow(Context c) {
        try (Cursor cursor = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
                new String[]{FILE_NAME},
                MediaStore.MediaColumns._ID + " ASC")) {
            if (cursor != null && cursor.moveToFirst()) {
                return Uri.withAppendedPath(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.toString(cursor.getLong(0)));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Removes the timestamped files older versions created, plus any duplicate of the fixed name. */
    private static void deleteLegacy(Context c, Uri keep) {
        try (Cursor cursor = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + " = ? OR "
                        + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                new String[]{FILE_NAME, LEGACY_PREFIX + "%"},
                null)) {
            while (cursor != null && cursor.moveToNext()) {
                Uri row = Uri.withAppendedPath(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.toString(cursor.getLong(0)));
                if (!row.equals(keep)) {
                    try {
                        c.getContentResolver().delete(row, null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
