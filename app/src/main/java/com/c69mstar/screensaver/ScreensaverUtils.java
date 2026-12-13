package com.c69mstar.screensaver;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.view.WindowManager;
import android.view.WindowMetrics;

/** The small amount of Onyx/Android plumbing shared by the activity and the overlay service. */
public final class ScreensaverUtils {
    public static final String ONYX_PACKAGE = "com.onyx";
    public static final String ONYX_SETTINGS_CLASS = "com.onyx.common.setting.ui.SettingContainerActivity";
    public static final String ACTION_DREAM_STYLE = "onyx.settings.action.DREAM_STYLE_SETTING";
    public static final String ACTION_LAUNCHER_SCREENSAVER = "onyx.settings.action.LAUNCHER_SCREENSAVER_SETTING";

    private ScreensaverUtils() {}

    public static boolean hasOnyx(Context c) {
        try {
            c.getPackageManager().getPackageInfo(ONYX_PACKAGE, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Opens Boox's hidden screensaver page. SettingContainerActivity is exported and maps these actions in code,
     * although its intent filter does not list them, so the component is named explicitly.
     */
    public static boolean openScreensaverSettings(Context c) {
        for (String action : new String[]{ACTION_DREAM_STYLE, ACTION_LAUNCHER_SCREENSAVER}) {
            Intent i = new Intent(action).setComponent(new ComponentName(ONYX_PACKAGE, ONYX_SETTINGS_CLASS));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                c.startActivity(i);
                return true;
            } catch (Exception ignored) {
                // Try the next action, then Android's own settings.
            }
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Real panel bounds in the current rotation, in pixels. */
    public static Point panelSize(Context c) {
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return new Point(758, 1024);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = wm.getMaximumWindowMetrics();
            return new Point(metrics.getBounds().width(), metrics.getBounds().height());
        }
        Point p = new Point();
        //noinspection deprecation
        wm.getDefaultDisplay().getRealSize(p);
        return p;
    }

    /** The panel as Boox keeps the sticker: portrait, short side first. */
    public static Point portraitPanelSize(Context c) {
        Point p = panelSize(c);
        return p.x <= p.y ? p : new Point(p.y, p.x);
    }

    public static String screenDescription(Context c) {
        Point p = panelSize(c);
        return p.x + " x " + p.y + " px";
    }

    public static ComponentName overlayComponent(Context c) {
        return new ComponentName(c, OverlayService.class);
    }

    public static boolean accessibilityEnabled(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (list == null) return false;
        ComponentName me = overlayComponent(c);
        for (String entry : list.split(":")) {
            ComponentName other = ComponentName.unflattenFromString(entry);
            if (other != null && other.equals(me)) return true;
        }
        return false;
    }

    public static void openAccessibilitySettings(Context c) {
        try {
            c.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    /** True when the app may write and delete files in shared storage (needed to manage Boox's Pictures copy). */
    public static boolean allFilesAccess() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    /** Opens the "All files access" screen for this app, falling back to the general list. */
    public static void requestAllFilesAccess(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    /**
     * Root shortcut for the manual toggle: adds this app's service to the secure accessibility list and turns
     * accessibility on. The system binds the service from the settings change; no reboot needed.
     */
    public static boolean enableAccessibilityWithRoot(Context c) {
        Process process = null;
        try {
            String component = c.getPackageName() + "/" + OverlayService.class.getName();
            String current = Settings.Secure.getString(
                    c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder list = new StringBuilder();
            if (current != null) {
                for (String entry : current.split(":")) {
                    if (entry.isEmpty() || entry.equals(component)) continue;
                    if (list.length() > 0) list.append(':');
                    list.append(entry);
                }
            }
            if (list.length() > 0) list.append(':');
            list.append(component);
            String command = "settings put secure enabled_accessibility_services " + list
                    + " && settings put secure accessibility_enabled 1";
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            byte[] buffer = new byte[512];
            // Drain, then wait.
            while (process.getInputStream().read(buffer) >= 0) {
                // Ignore whatever su prints.
            }
            return process.waitFor() == 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }

    public static boolean interactive(Context c) {
        android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    public static String model() {
        String model = Build.MODEL == null ? "?" : Build.MODEL;
        String device = Build.DEVICE == null ? "?" : Build.DEVICE;
        return model + " (" + device + ")";
    }
}
