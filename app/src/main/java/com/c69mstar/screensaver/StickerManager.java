package com.c69mstar.screensaver;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;

/**
 * Boox's Transparent screensaver reads one PNG from its private store:
 * {@code /sdcard/Pictures/Sticker/sticker_<timestamp>.png}. It reads it at every sleep, so overwriting that file
 * between sleeps changes the next sleep screen. The path is chosen once in Boox's Lockscreen Sticker picker; an app
 * cannot choose it, but it can find the newest sticker and - with the owner's one-time write consent, or because it
 * created the file itself - replace its bytes.
 */
public final class StickerManager {
    public static final String STICKER_FOLDER = "Pictures/Sticker/";
    public static final String PICK_NAME = "transparent-overlay.png";

    public static final class Ref {
        public final Uri uri;
        public final String path;
        public final String owner;

        Ref(Uri uri, String path, String owner) {
            this.uri = uri;
            this.path = path;
            this.owner = owner;
        }
    }

    private StickerManager() {}

    public static String readPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    public static boolean canRead(Context c) {
        return c.checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    private static Uri collection() {
        return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    /** The sticker album only exists on Android 10 and later. */
    public static boolean supported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    /** The newest {@code Pictures/Sticker/sticker_*.png}, the one Boox made last. */
    public static Ref findNewest(Context c) {
        if (!supported()) return null;
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        };
        String selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND "
                + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
        String[] args = {"%" + STICKER_FOLDER.replace("/", "") + "%", "sticker_%.png"};
        try (Cursor cursor = c.getContentResolver().query(
                collection(), projection, selection, args,
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            long id = cursor.getLong(0);
            String path = cursor.isNull(1) ? null : cursor.getString(1);
            String owner = cursor.isNull(2) ? null : cursor.getString(2);
            return new Ref(Uri.withAppendedPath(collection(), Long.toString(id)), path, owner);
        } catch (Exception e) {
            return null;
        }
    }

    /** An image this app owns in the Sticker album, so a first-time pick can be offered to Boox. */
    public static Ref findOwnPick(Context c) {
        if (!supported()) return null;
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        };
        String selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND "
                + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ? AND "
                + MediaStore.MediaColumns.OWNER_PACKAGE_NAME + " = ?";
        String[] args = {"%" + STICKER_FOLDER.replace("/", "") + "%", "transparent-overlay%", c.getPackageName()};
        try (Cursor cursor = c.getContentResolver().query(
                collection(), projection, selection, args,
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            return new Ref(
                    Uri.withAppendedPath(collection(), Long.toString(cursor.getLong(0))),
                    cursor.isNull(1) ? null : cursor.getString(1),
                    cursor.isNull(2) ? null : cursor.getString(2));
        } catch (Exception e) {
            return null;
        }
    }

    /** Puts a PNG into the gallery's Sticker album and returns the row, so the user can pick it once in Boox. */
    public static Ref placePick(Context c, byte[] png) throws Exception {
        if (!supported()) throw new IllegalStateException("This Android version has no sticker album");
        Ref mine = findOwnPick(c);
        if (mine != null) {
            write(c, mine.uri, png);
            return mine;
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, PICK_NAME);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, STICKER_FOLDER);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = c.getContentResolver().insert(collection(), values);
        if (uri == null) throw new IllegalStateException("Android refused to create Pictures/Sticker/" + PICK_NAME);
        try (OutputStream out = c.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IllegalStateException("Android refused to write the pick file");
            out.write(png);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        c.getContentResolver().update(uri, done, null, null);
        return new Ref(uri, null, c.getPackageName());
    }

    /** True when this app owns the row (its own pick) and can write it without asking. */
    public static boolean owned(Context c, Ref ref) {
        return ref != null && c.getPackageName().equals(ref.owner);
    }

    public static byte[] read(Context c, Uri uri) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new IllegalStateException("The sticker could not be opened");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    public static void write(Context c, Uri uri, byte[] bytes) throws Exception {
        try (OutputStream out = c.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IllegalStateException("Android refused to open the sticker for writing");
            out.write(bytes);
            out.flush();
        }
    }

    /** The system's one-time consent to change a picture this app does not own (Android 11+). */
    public static IntentSender writeRequest(Context c, Uri uri) {
        if (Build.VERSION.SDK_INT < 30) return null;
        try {
            return MediaStore.createWriteRequest(c.getContentResolver(), Collections.singletonList(uri)).getIntentSender();
        } catch (Exception e) {
            return null;
        }
    }

    public static void backup(Context c, Uri uri, File target) throws Exception {
        byte[] bytes = read(c, uri);
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
        }
    }

    public static byte[] backupBytes(Context c) {
        File f = Prefs.stickerBackup(c);
        if (!f.isFile() || f.length() == 0) return null;
        try (InputStream in = new java.io.FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    public static void deleteBackup(Context c) {
        //noinspection ResultOfMethodCallIgnored
        Prefs.stickerBackup(c).delete();
        Prefs.setStickerBackupValid(c, false);
    }

    public static String describe(Ref ref) {
        if (ref == null) return "none found";
        if (ref.path != null && !ref.path.isEmpty()) return ref.path;
        return ref.uri.toString();
    }
}
