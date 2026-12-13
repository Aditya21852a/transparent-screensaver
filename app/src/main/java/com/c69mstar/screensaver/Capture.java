package com.c69mstar.screensaver;

import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/**
 * Takes the page with root: {@code su -c screencap -p}.
 *
 * With root there is no MediaProjection consent dialog and no foreground-service notification. The PNG is
 * written straight into the app's private storage, so Boox's own sleep screen can be covered completely by
 * an opaque composite of "page + chosen PNG" - which also hides Boox's lock mark, clock and bottom bar.
 */
public final class Capture {
    private Capture() {}

    /** True when {@code su} answers with uid 0 (Magisk/KernelSU prompt already granted). */
    public static boolean available() {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            String out = readText(process.getInputStream());
            int code = waitFor(process, 4000);
            return code == 0 && out.contains("uid=0");
        } catch (Throwable t) {
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }

    /** Captures the current display into {@code target}. Blocking; call from a worker thread. */
    public static boolean grab(File target) {
        Process process = null;
        Thread drain = null;
        try {
            process = new ProcessBuilder("su", "-c", "screencap -p").start();
            final InputStream errors = process.getErrorStream();
            drain = new Thread(() -> {
                try {
                    byte[] buffer = new byte[512];
                    while (errors.read(buffer) >= 0) {
                        // Drain, or su can block on a full pipe.
                    }
                } catch (Exception ignored) {
                }
            });
            drain.start();

            File temp = new File(target.getAbsolutePath() + ".tmp");
            try (InputStream in = process.getInputStream();
                 OutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            int code = waitFor(process, 8000);
            if (code != 0 || temp.length() < 64) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                return false;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(temp.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                return false;
            }
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            if (!temp.renameTo(target)) {
                try (InputStream in = new java.io.FileInputStream(temp);
                     OutputStream out = new FileOutputStream(target)) {
                    byte[] buffer = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            return true;
        } catch (Throwable t) {
            if (process != null) process.destroy();
            return false;
        } finally {
            if (drain != null) {
                try {
                    drain.join(500);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private static String readText(InputStream in) {
        StringBuilder sb = new StringBuilder();
        try (InputStream stream = in) {
            byte[] buffer = new byte[1024];
            int n;
            while ((n = stream.read(buffer)) > 0) sb.append(new String(buffer, 0, n));
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private static int waitFor(Process process, long millis) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                return process.waitFor(millis, TimeUnit.MILLISECONDS) ? process.exitValue() : -1;
            }
            return process.waitFor();
        } catch (Throwable t) {
            return -1;
        }
    }
}
