package com.c69mstar.screensaver;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One screen: choose a picture, choose how it is drawn, turn it on.
 *
 * Two routes to a transparent sleep screen are offered because Boox firmware differs:
 *
 * - Overlay: an accessibility window is laid over Boox's doze dream after the screen turns off. It keeps whatever
 *   page was on screen, at the cost of one accessibility service.
 * - Sticker: Boox's own Transparent style already draws a snapshot of the page, then paints a sticker PNG over it.
 *   This app overwrites that sticker with the chosen picture, which keeps the exact page with no service at all.
 */
public class MainActivity extends AppCompatActivity {
    private static final int REQ_PICK = 1;
    private static final int REQ_READ = 2;
    private static final int REQ_WRITE = 3;
    private static final int REQ_ACCESSIBILITY = 4;

    private ImageView preview;
    private TextView textDevice;
    private TextView textDelay;
    private TextView textStatus;
    private TextView textLog;
    private TextView textHint;
    private RadioGroup groupMode;
    private RadioGroup groupFit;
    private CheckBox checkSafeArea;
    private SeekBar seekDelay;
    private Switch switchActive;
    private Button buttonPick;
    private Button buttonTest;
    private Button buttonAccessibility;
    private Button buttonOnyx;
    private Button buttonSync;
    private Button buttonRestore;

    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private boolean binding;
    private int previewGeneration;
    private boolean pendingRestore;
    private Boolean rootAvailable;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        preview = findViewById(R.id.imagePreview);
        textDevice = findViewById(R.id.textDevice);
        textDelay = findViewById(R.id.textDelay);
        textStatus = findViewById(R.id.textStatus);
        textLog = findViewById(R.id.textLog);
        textHint = findViewById(R.id.textPreviewHint);
        groupMode = findViewById(R.id.groupMode);
        groupFit = findViewById(R.id.groupFit);
        checkSafeArea = findViewById(R.id.checkSafeArea);
        seekDelay = findViewById(R.id.seekDelay);
        switchActive = findViewById(R.id.switchActive);
        buttonPick = findViewById(R.id.buttonPick);
        buttonTest = findViewById(R.id.buttonTest);
        buttonAccessibility = findViewById(R.id.buttonAccessibility);
        buttonOnyx = findViewById(R.id.buttonOnyx);
        buttonSync = findViewById(R.id.buttonSync);
        buttonRestore = findViewById(R.id.buttonRestore);

        buttonPick.setOnClickListener(v -> pickImage());
        buttonTest.setOnClickListener(v -> testOverlay());
        buttonAccessibility.setOnClickListener(v -> requestOverlayService());
        buttonOnyx.setOnClickListener(v -> openOnyx());
        buttonSync.setOnClickListener(v -> syncSticker());
        buttonRestore.setOnClickListener(v -> restoreSticker());

        switchActive.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) return;
            Prefs.setActive(this, isChecked);
            status(isChecked ? "Screensaver on." : "Screensaver off.");
            if (isChecked) {
                background.execute(() -> {
                    try {
                        OnyxImage.cleanup(this);
                    } catch (Throwable ignored) {
                    }
                });
                if (isSticker()) {
                    ensureReadThenSync();
                } else {
                    if (isCapture()) probeRoot();
                    if (!ScreensaverUtils.accessibilityEnabled(this)) {
                        status("Turning on “Transparent Screensaver overlay”…");
                        requestOverlayService();
                    }
                    if (isCapture() && !ScreensaverUtils.allFilesAccess()) {
                        status("Allow “All files access” so the app can manage Boox’s sleep image.");
                        ScreensaverUtils.requestAllFilesAccess(this);
                    }
                }
            } else if (isSticker()) {
                Prefs.log(this, "Sticker left in place; restore it if you want Boox's picture back");
            }
        });

        groupMode.setOnCheckedChangeListener((group, checkedId) -> {
            if (binding) return;
            String mode = checkedId == R.id.radioSticker ? Prefs.MODE_STICKER
                    : checkedId == R.id.radioCapture ? Prefs.MODE_CAPTURE
                    : Prefs.MODE_OVERLAY;
            Prefs.setMode(this, mode);
            updateModeViews();
            refreshPreview();
            if (isSticker() && Prefs.active(this)) ensureReadThenSync();
            else if (isCapture()) {
                status("Capture mode.");
                probeRoot();
            } else {
                status("Overlay mode.");
            }
        });

        groupFit.setOnCheckedChangeListener((group, checkedId) -> {
            if (binding) return;
            Prefs.setFit(this, checkedId == R.id.radioCover ? Prefs.FIT_COVER : Prefs.FIT_CONTAIN);
            refreshPreview();
        });

        checkSafeArea.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) return;
            Prefs.setSafeArea(this, isChecked);
            refreshPreview();
        });

        seekDelay.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                long ms = delayFor(progress);
                textDelay.setText("Wait after the screen turns off: " + formatSeconds(ms));
                if (fromUser) Prefs.setDelayMs(MainActivity.this, ms);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        updateAll();

        // Remove the timestamped images older versions left in Downloads; only the reusable one is kept.
        background.execute(() -> {
            try {
                OnyxImage.cleanup(this);
            } catch (Throwable ignored) {
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!binding) updateAll();
    }

    @Override
    protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- state

    private boolean isSticker() {
        return Prefs.MODE_STICKER.equals(Prefs.mode(this));
    }

    private boolean isCapture() {
        return Prefs.MODE_CAPTURE.equals(Prefs.mode(this));
    }

    private static long delayFor(int progress) {
        return (progress + 1L) * 250L;
    }

    private static String formatSeconds(long ms) {
        if (ms % 1000 == 0) return (ms / 1000) + " s";
        return String.format(java.util.Locale.US, "%.2f s", ms / 1000f);
    }

    private void updateAll() {
        binding = true;
        textDevice.setText(ScreensaverUtils.model()
                + " · Android " + android.os.Build.VERSION.RELEASE
                + " · " + ScreensaverUtils.screenDescription(this));

        if (isSticker()) groupMode.check(R.id.radioSticker);
        else if (isCapture()) groupMode.check(R.id.radioCapture);
        else groupMode.check(R.id.radioOverlay);

        if (Prefs.FIT_COVER.equals(Prefs.fit(this))) groupFit.check(R.id.radioCover);
        else groupFit.check(R.id.radioContain);

        checkSafeArea.setChecked(Prefs.safeArea(this));
        long delay = Prefs.delayMs(this);
        int progress = (int) Math.max(0, Math.min(18, delay / 250 - 1));
        seekDelay.setProgress(progress);
        textDelay.setText("Wait after the screen turns off: " + formatSeconds(delayFor(progress)));
        switchActive.setChecked(Prefs.active(this));
        binding = false;

        updateModeViews();
        refreshPreview();
        textLog.setText(Prefs.lastLog(this));
        renderStatus();
        buttonRestore.setEnabled(Prefs.stickerBackupValid(this));
    }

    private void updateModeViews() {
        boolean sticker = isSticker();
        boolean capture = isCapture();
        checkSafeArea.setVisibility(sticker ? View.VISIBLE : View.GONE);
        buttonSync.setVisibility(sticker ? View.VISIBLE : View.GONE);
        buttonRestore.setVisibility(sticker ? View.VISIBLE : View.GONE);
        buttonAccessibility.setVisibility(sticker ? View.GONE : View.VISIBLE);
        buttonOnyx.setVisibility(capture ? View.GONE : View.VISIBLE);
        buttonTest.setVisibility(View.VISIBLE);
        if (sticker) {
            textHint.setText("Grey is empty; Boox shows the page snapshot through it. The centre square is what survives a sideways sleep.");
        } else if (capture) {
            textHint.setText("Grey is empty. Capture mode screenshots the page shortly after it changes, draws your PNG over it, and rewrites the one sleep image Boox keeps — so the next sleep already shows where you stopped. Boox's lock mark and clock are replaced automatically.");
        } else {
            textHint.setText("Grey is empty; the page underneath shows through it on the tablet.");
        }
        textStatus.setText("");
    }

    private void renderStatus() {
        StringBuilder sb = new StringBuilder();
        if (isSticker()) {
            sb.append("Mode: Boox sticker");
            Uri saved = Prefs.stickerUri(this);
            sb.append(" · target: ").append(saved == null ? "not chosen yet" : shorten(saved.getLastPathSegment()));
            if (Prefs.stickerBackupValid(this)) sb.append(" · original saved");
        } else if (isCapture()) {
            sb.append("Mode: capture · service ")
                    .append(ScreensaverUtils.accessibilityEnabled(this) ? "enabled" : "off")
                    .append(OverlayService.connected() ? " and running" : " and not connected");
            sb.append(android.os.Build.VERSION.SDK_INT >= 30
                    ? " · screenshot ready"
                    : " · needs root on this Android version");
        } else {
            sb.append("Mode: overlay · service ")
                    .append(ScreensaverUtils.accessibilityEnabled(this) ? "enabled" : "off")
                    .append(OverlayService.connected() ? " and running" : " and not connected");
        }
        sb.append(Prefs.active(this) ? " · active" : " · inactive");
        textStatus.setText(sb.toString());
    }

    private static String shorten(String path) {
        if (path == null) return "?";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private void status(String message) {
        Prefs.log(this, message);
        textStatus.setText(message);
        textLog.setText(Prefs.lastLog(this));
        renderStatus();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- picture

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (Exception e) {
            status("No file picker is available on this device.");
        }
    }

    private void importPicture(Uri uri) {
        status("Reading the picture…");
        background.execute(() -> {
            String message;
            try {
                File target = Prefs.sourceFile(this);
                ImagePrep.copyUri(this, uri, target);
                Bitmap check = ImagePrep.decode(target, 512);
                int w = check.getWidth();
                int h = check.getHeight();
                boolean alpha = check.hasAlpha();
                check.recycle();
                message = "Picture ready: " + w + " x " + h + (alpha ? " with transparency." : ".");
            } catch (Throwable t) {
                message = "Could not read that picture: " + t.getMessage();
            }
            final String result = message;
            runOnUiThread(() -> {
                status(result);
                refreshPreview();
                if (Prefs.active(this) && isSticker()) ensureReadThenSync();
            });
        });
    }

    private void refreshPreview() {
        final int generation = ++previewGeneration;
        final File source = Prefs.sourceFile(this);
        if (!source.isFile() || source.length() == 0) {
            preview.setImageDrawable(null);
            return;
        }
        final Point panel = ScreensaverUtils.portraitPanelSize(this);
        final boolean cover = Prefs.FIT_COVER.equals(Prefs.fit(this));
        final boolean safe = isSticker() && Prefs.safeArea(this);
        background.execute(() -> {
            Bitmap rendered = null;
            try {
                Bitmap decoded = ImagePrep.decode(source, 1600);
                float scale = 640f / Math.max(panel.x, panel.y);
                int w = Math.max(1, Math.round(panel.x * scale));
                int h = Math.max(1, Math.round(panel.y * scale));
                rendered = ImagePrep.render(decoded, w, h, cover, safe);
                decoded.recycle();
            } catch (Throwable ignored) {
            }
            final Bitmap result = rendered;
            runOnUiThread(() -> {
                if (generation != previewGeneration) {
                    if (result != null) result.recycle();
                    return;
                }
                if (result != null) preview.setImageBitmap(result);
            });
        });
    }

    // ---------------------------------------------------------------- overlay

    private void testOverlay() {
        if (isSticker()) {
            status("Sticker mode has no live preview. Pick a PNG, write the sticker, then lock the tablet.");
            return;
        }
        if (!ScreensaverUtils.accessibilityEnabled(this)) {
            status("Enable “Transparent Screensaver overlay” first.");
            requestOverlayService();
            return;
        }
        if (!OverlayService.connected()) {
            status("The overlay service is starting; try again in a second.");
            return;
        }
        if (!Prefs.sourceFile(this).isFile()) {
            status("Choose a PNG first.");
            return;
        }
        if (!OverlayService.showTest(this, 4000L)) {
            status("The overlay service is not connected.");
        } else {
            status(isCapture()
                    ? "Capturing this screen and drawing your PNG over it for four seconds."
                    : "Showing the picture for four seconds.");
        }
    }

    /** Checks {@code su} off the main thread; the answer is shown in the status line. */
    private void probeRoot() {
        rootAvailable = null;
        background.execute(() -> {
            final boolean ok = Capture.available();
            runOnUiThread(() -> {
                rootAvailable = ok;
                if (!isCapture()) return;
                status(ok
                        ? "Root found; it is used only if the built-in screenshot fails."
                        : "No root needed: the overlay service takes the screenshot itself.");
            });
        });
    }

    /** In capture mode, turn the service on through su when possible; otherwise open the accessibility list. */
    private void requestOverlayService() {
        if (!isCapture()) {
            openAccessibilitySettings();
            return;
        }
        status("Enabling the overlay service…");
        background.execute(() -> {
            boolean ok = Capture.available() && ScreensaverUtils.enableAccessibilityWithRoot(this);
            runOnUiThread(() -> {
                if (ok) {
                    status("Overlay service enabled with root.");
                    background.execute(() -> {
                        try {
                            Thread.sleep(1200L);
                        } catch (InterruptedException ignored) {
                        }
                        runOnUiThread(this::updateAll);
                    });
                } else {
                    status("Enable “Transparent Screensaver overlay” in the list that opens.");
                    openAccessibilitySettings();
                }
            });
        });
    }

    private void openAccessibilitySettings() {
        try {
            startActivityForResult(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS), REQ_ACCESSIBILITY);
        } catch (Exception e) {
            status("Accessibility settings could not be opened.");
        }
    }

    // ---------------------------------------------------------------- sticker

    private void ensureReadThenSync() {
        if (!StickerManager.canRead(this)) {
            requestPermissions(new String[]{StickerManager.readPermission()}, REQ_READ);
            return;
        }
        syncSticker();
    }

    private static final class Outcome {
        String message;
        Uri consentUri;
        boolean openOnyx;
        boolean restoreDone;
    }

    private void syncSticker() {
        if (!Prefs.sourceFile(this).isFile()) {
            status("Choose a PNG first.");
            return;
        }
        if (!StickerManager.canRead(this)) {
            requestPermissions(new String[]{StickerManager.readPermission()}, REQ_READ);
            return;
        }
        status("Preparing the sticker…");
        pendingRestore = false;
        background.execute(() -> {
            Outcome out = new Outcome();
            try {
                byte[] png = renderPayload();
                StickerManager.Ref ref = StickerManager.findNewest(this);
                if (ref == null) ref = StickerManager.findOwnPick(this);
                if (ref == null) {
                    StickerManager.placePick(this, png);
                    out.message = "Added Pictures/Sticker/" + StickerManager.PICK_NAME
                            + ". Pick that picture once in Boox's Transparent style, then tap “Write the sticker now” again.";
                    out.openOnyx = true;
                } else {
                    if (!StickerManager.owned(this, ref) && !Prefs.stickerBackupValid(this)) {
                        try {
                            StickerManager.backup(this, ref.uri, Prefs.stickerBackup(this));
                            Prefs.setStickerBackupValid(this, true);
                        } catch (Throwable ignored) {
                            // A missing backup only means restoring falls back to Boox's own picker.
                        }
                    }
                    try {
                        StickerManager.write(this, ref.uri, png);
                        Prefs.setStickerUri(this, ref.uri);
                        out.message = "Sticker updated: " + StickerManager.describe(ref);
                    } catch (SecurityException se) {
                        savePending(png, ref.uri);
                        out.consentUri = ref.uri;
                        out.message = "Android needs your one-time permission to change Boox's sticker.";
                    }
                }
            } catch (Throwable t) {
                out.message = "Sticker update failed: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            publish(out);
        });
    }

    private void restoreSticker() {
        byte[] backup = StickerManager.backupBytes(this);
        if (backup == null) {
            status("No copy of Boox's sticker was saved.");
            return;
        }
        status("Putting Boox's sticker back…");
        pendingRestore = true;
        background.execute(() -> {
            Outcome out = new Outcome();
            try {
                StickerManager.Ref ref = currentSticker();
                if (ref == null) {
                    out.message = "Boox's sticker was not found any more; pick one in Boox again.";
                } else {
                    try {
                        StickerManager.write(this, ref.uri, backup);
                        Prefs.setStickerUri(this, ref.uri);
                        out.message = "Boox's original sticker is back.";
                    } catch (SecurityException se) {
                        savePending(backup, ref.uri);
                        out.consentUri = ref.uri;
                        out.message = "Android needs permission to restore Boox's sticker.";
                    }
                }
            } catch (Throwable t) {
                out.message = "Restore failed: " + t.getMessage();
            }
            if (out.consentUri == null && out.message != null && out.message.startsWith("Boox's original")) {
                out.restoreDone = true;
            }
            publish(out);
        });
    }

    private StickerManager.Ref currentSticker() {
        StickerManager.Ref ref = StickerManager.findNewest(this);
        if (ref == null) ref = StickerManager.findOwnPick(this);
        if (ref == null) {
            Uri saved = Prefs.stickerUri(this);
            if (saved != null) ref = new StickerManager.Ref(saved, null, null);
        }
        return ref;
    }

    private void publish(Outcome out) {
        runOnUiThread(() -> {
            if (out.consentUri != null) {
                status(out.message);
                requestWriteConsent(out.consentUri);
                return;
            }
            if (out.restoreDone) {
                Prefs.setStickerBackupValid(this, false);
            }
            status(out.message == null ? "Nothing to do." : out.message);
            if (out.openOnyx) openOnyx();
            buttonRestore.setEnabled(Prefs.stickerBackupValid(this));
        });
    }

    private byte[] renderPayload() throws Exception {
        Point panel = ScreensaverUtils.portraitPanelSize(this);
        Bitmap source = ImagePrep.decode(Prefs.sourceFile(this), Math.max(panel.x, panel.y));
        Bitmap rendered;
        try {
            rendered = ImagePrep.render(source, panel.x, panel.y,
                    Prefs.FIT_COVER.equals(Prefs.fit(this)), Prefs.safeArea(this));
        } finally {
            source.recycle();
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!rendered.compress(Bitmap.CompressFormat.PNG, 100, bytes)) {
                throw new IllegalStateException("PNG encoding failed");
            }
            return bytes.toByteArray();
        } finally {
            rendered.recycle();
        }
    }

    private void savePending(byte[] png, Uri uri) {
        try (OutputStream out = new FileOutputStream(Prefs.pendingSticker(this))) {
            out.write(png);
        } catch (Exception ignored) {
        }
        Prefs.setStickerUri(this, uri);
    }

    private void requestWriteConsent(Uri uri) {
        IntentSender sender = StickerManager.writeRequest(this, uri);
        if (sender == null) {
            status("This Android version cannot grant write access to Boox's sticker.");
            return;
        }
        try {
            startIntentSenderForResult(sender, REQ_WRITE, null, 0, 0, 0);
        } catch (Exception e) {
            status("The write request could not be shown: " + e.getMessage());
        }
    }

    private void finishPendingWrite() {
        Uri uri = Prefs.stickerUri(this);
        File file = Prefs.pendingSticker(this);
        if (uri == null || !file.isFile()) {
            status("Nothing was waiting to be written.");
            return;
        }
        final boolean restore = pendingRestore;
        background.execute(() -> {
            String message;
            try {
                byte[] bytes = readFile(file);
                StickerManager.write(this, uri, bytes);
                message = restore ? "Boox's original sticker is back." : "Sticker updated.";
            } catch (Throwable t) {
                message = "Writing failed: " + t.getMessage();
            }
            final String result = message;
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            runOnUiThread(() -> {
                if (restore && result.endsWith("is back.")) Prefs.setStickerBackupValid(this, false);
                status(result);
                buttonRestore.setEnabled(Prefs.stickerBackupValid(this));
            });
        });
    }

    private static byte[] readFile(File file) throws Exception {
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    private void openOnyx() {
        if (!ScreensaverUtils.hasOnyx(this)) {
            status("This does not look like a Boox device.");
            return;
        }
        ScreensaverUtils.openScreensaverSettings(this);
    }

    // ---------------------------------------------------------------- results

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                importPicture(data.getData());
            }
            return;
        }
        if (requestCode == REQ_WRITE) {
            if (resultCode == Activity.RESULT_OK) finishPendingWrite();
            else status("Permission was declined; Boox's sticker was left alone.");
            return;
        }
        if (requestCode == REQ_ACCESSIBILITY) {
            updateAll();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_READ) return;
        if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            syncSticker();
        } else {
            status("Without photo access the app cannot find the sticker Boox reads.");
        }
    }
}
