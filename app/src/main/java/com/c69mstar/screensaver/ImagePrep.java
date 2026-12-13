package com.c69mstar.screensaver;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Decoding, scaling and PNG encoding. Everything stays ARGB_8888 so the alpha survives. */
public final class ImagePrep {
    /** Boox keeps a centred square of 0.75 of the short side when the tablet sleeps on its side. */
    public static final float SAFE_FRACTION = 0.75f;

    private ImagePrep() {}

    public static void copyUri(Context c, Uri uri, File target) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new IllegalStateException("The picked file could not be opened");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    /** Decodes a picture, subsampling very large files so a 2 GB reader does not run out of memory. */
    public static Bitmap decode(File file, int maxDimension) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (longest / (sample * 2) >= maxDimension) sample *= 2;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (bitmap == null) throw new IllegalStateException("The PNG could not be decoded");
        return bitmap;
    }

    public static Bitmap decode(File file) {
        return decode(file, 2048);
    }

    /**
     * Renders {@code source} onto a transparent sheet of exactly {@code width} x {@code height}.
     *
     * @param cover true = fill the target and crop the overflow, false = fit the whole picture inside
     * @param safeArea shrink the target to the square that survives both sleep orientations
     */
    public static Bitmap render(Bitmap source, int width, int height, boolean cover, boolean safeArea) {
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        RectF destination = new RectF(0, 0, width, height);
        if (safeArea) {
            float side = Math.round(SAFE_FRACTION * Math.min(width, height));
            float left = (width - side) / 2f;
            float top = (height - side) / 2f;
            destination.set(left, top, left + side, top + side);
        }

        Rect srcRect = new Rect(0, 0, source.getWidth(), source.getHeight());
        if (cover) {
            float scale = Math.max(destination.width() / source.getWidth(), destination.height() / source.getHeight());
            float cropW = destination.width() / scale;
            float cropH = destination.height() / scale;
            float left = (source.getWidth() - cropW) / 2f;
            float top = (source.getHeight() - cropH) / 2f;
            srcRect.set(Math.round(left), Math.round(top), Math.round(left + cropW), Math.round(top + cropH));
        } else {
            float scale = Math.min(destination.width() / source.getWidth(), destination.height() / source.getHeight());
            float drawW = source.getWidth() * scale;
            float drawH = source.getHeight() * scale;
            float left = destination.left + (destination.width() - drawW) / 2f;
            float top = destination.top + (destination.height() - drawH) / 2f;
            destination.set(left, top, left + drawW, top + drawH);
        }

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        paint.setFilterBitmap(true);
        paint.setDither(true);
        canvas.drawBitmap(source, srcRect, destination, paint);
        return out;
    }

    public static Bitmap render(Context c, int width, int height, boolean cover, boolean safeArea) {
        File source = Prefs.sourceFile(c);
        if (!source.isFile() || source.length() == 0) return null;
        Bitmap decoded = decode(source);
        try {
            return render(decoded, width, height, cover, safeArea);
        } finally {
            decoded.recycle();
        }
    }

    public static void writePng(Bitmap bitmap, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File temp = new File(target.getAbsolutePath() + ".tmp");
        try (OutputStream out = new FileOutputStream(temp)) {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("PNG encoding failed");
            }
        }
        if (target.exists() && !target.delete()) {
            // The rename below still replaces it on most file systems.
        }
        if (!temp.renameTo(target)) {
            try (InputStream in = new java.io.FileInputStream(temp);
                 OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            temp.delete();
        }
    }
}
