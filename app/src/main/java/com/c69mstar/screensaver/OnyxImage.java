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

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Manages the standby image Boox displays when the tablet sleeps.
 *
 * <p>Onyx's system process listens for {@code onyx.action.SCREENSAVER} with {@code type = 16}, a {@code file}
 * path and {@code show_result_hint}. It copies that file into {@code /storage/emulated/0/Pictures/} and keeps
 * it as the screensaver. Crucially, if a file with the same name already exists there it reuses the old copy,
 * which is why overwriting the Downloads source did nothing.</p>
 *
 * <p>So the app works on the Pictures copy itself: it finds the newest {@code transparent-sleep-*.png} Boox
 * kept, and rewrites that file in place whenever the page changes. The dream reads the same path, so the next
 * sleep already shows the current page, with no extra copies and no one-sleep delay. Older copies are deleted,
 * but only files whose name starts with our prefix, never the user's own pictures.</p>
 */
public final class OnyxImage {
    private static final String ACTION_SCREENSAVER = "onyx.action.SCREENSAVER";
    private static final int TYPE_SCREENSAVER = 16;
    private static final String PREFIX = "transparent-sleep-";
    private static final String DOWNLOAD_PATH = "/storage/emulated/0/Download/";

    private OnyxImage() {}

    /** Saves {@code bitmap} over Boox's current sleep image, creating one only if none exists yet. */
    public static boolean apply(Context c, Bitmap bitmap) {
        try {
            File active = active(c);
            if (active != null && write(active, bitmap)) {
                prune(c, active);
                Prefs.log(c, "Updated Boox's sleep image in place");
                return true;
            }
            return bootstrap(c, bitmap);
        } catch (Throwable t) {
            Prefs.log(c, "Could not set Boox's sleep image: " + t.getMessage());
            return false;
        }
    }

    /** Removes every sleep image except the newest, without touching any other picture. */
    public static void cleanup(Context c) {
        try {
            File keep = active(c);
            prune(c, keep);
            Prefs.log(c, "Removed older sleep images");
        } catch (Throwable ignored) {
        }
    }

    /** The newest {@code transparent-sleep-*.png} Boox has copied into Pictures. */
    private static File active(Context c) {
        File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        return newest(pictures, null, 2);
    }

    private static File newest(File dir, File best, int depth) {
        if (dir == null || depth < 0 || !dir.isDirectory()) return best;
        File[] files = dir.listFiles();
        if (files == null) return best;
        for (File f : files) {
            if (f.isDirectory()) {
                best = newest(f, best, depth - 1);
            } else if (isOurs(f) && (best == null || f.lastModified() > best.lastModified())) {
                best = f;
            }
        }
        return best;
    }

    private static boolean isOurs(File f) {
        String name = f.getName();
        return name.startsWith(PREFIX) && name.toLowerCase().endsWith(".png");
    }

    private static boolean write(File file, Bitmap bitmap) {
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return false;
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * First run, or the Boox copy vanished: write a new picture into Pictures (or Downloads without All-files
     * access), tell Boox about it, and sweep the older copies.
     */
    private static boolean bootstrap(Context c, Bitmap bitmap) {
        String name = PREFIX + System.currentTimeMillis() + ".png";
        boolean stored = false;

        if (ScreensaverUtils.allFilesAccess()) {
            File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
            if (pictures != null && (pictures.isDirectory() || pictures.mkdirs())) {
                File target = new File(pictures, name);
                stored = write(target, bitmap);
            }
        }

        String path;
        if (!stored) {
            path = saveDownload(c, bitmap, name);
            if (path == null) {
                Prefs.log(c, "Downloads refused the image");
                return false;
            }
        } else {
            path = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), name).getAbsolutePath();
        }

        Intent intent = new Intent(ACTION_SCREENSAVER);
        intent.putExtra("type", TYPE_SCREENSAVER);
        intent.putExtra("file", path);
        intent.putExtra("show_result_hint", false);
        c.sendBroadcast(intent);
        Prefs.log(c, "Boox sleep image: " + path);

        File keep = new File(path);
        prune(c, keep);
        deleteDownloads(c);
        return true;
    }

    /** Fallback for when All-files access is not granted: hand Boox a file from the Downloads collection. */
    private static String saveDownload(Context c, Bitmap bitmap, String name) {
        if (Build.VERSION.SDK_INT < 29) return null;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri row = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (row == null) return null;
            try (OutputStream out = c.getContentResolver().openOutputStream(row, "wt")) {
                if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null;
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            c.getContentResolver().update(row, done, null, null);
            return DOWNLOAD_PATH + name;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Deletes older {@code transparent-sleep-*.png} files in Pictures, keeping {@code keep}. */
    private static void prune(Context c, File keep) {
        try {
            File pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
            deleteOlder(pictures, keep, 2);
        } catch (Throwable ignored) {
        }
    }

    private static void deleteOlder(File dir, File keep, int depth) {
        if (dir == null || depth < 0 || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                deleteOlder(f, keep, depth - 1);
            } else if (isOurs(f) && !f.getAbsolutePath().equals(keep == null ? "" : keep.getAbsolutePath())) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /** Removes any sleep images older versions left in Downloads. */
    private static void deleteDownloads(Context c) {
        if (Build.VERSION.SDK_INT < 29) return;
        try (Cursor cursor = c.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ? OR " + MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
                new String[]{PREFIX + "%", "transparent-sleep.png"},
                null)) {
            while (cursor != null && cursor.moveToNext()) {
                Uri row = Uri.withAppendedPath(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.toString(cursor.getLong(0)));
                try {
                    c.getContentResolver().delete(row, null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
