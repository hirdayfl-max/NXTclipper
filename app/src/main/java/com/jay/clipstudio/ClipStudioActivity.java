package com.jay.clipstudio;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Offline-first batch video trimmer. It only reads a video URI explicitly selected
 * by the user through Android's Storage Access Framework. It does not connect to
 * course platforms, download URLs, or bypass protected streams.
 */
@UnstableApi
public class ClipStudioActivity extends Activity {
    private static final int REQUEST_VIDEO = 4101;
    private static final String PREFS = "clip_studio_project";
    private static final String KEY_URI = "source_uri";
    private static final String KEY_NAME = "source_name";
    private static final String KEY_CLIPS = "clips_json";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<ClipRow> clipRows = new ArrayList<>();
    private final List<ClipSpec> exportQueue = new ArrayList<>();

    private LinearLayout root;
    private LinearLayout clipContainer;
    private TextView sourceLabel;
    private TextView statusLabel;
    private TextView progressLabel;
    private ProgressBar progressBar;
    private Button chooseButton;
    private Button addButton;
    private Button exportButton;

    private Uri sourceUri;
    private String sourceName = "";
    private Transformer activeTransformer;
    private File activeTempFile;
    private int queueIndex = 0;
    private int completedCount = 0;
    private int failedCount = 0;
    private boolean exporting = false;
    private boolean progressPolling = false;
    private long exportStartedAt;

    private final Runnable progressRunnable = new Runnable() {
        @Override public void run() {
            if (!exporting || activeTransformer == null) return;
            try {
                ProgressHolder holder = new ProgressHolder();
                int state = activeTransformer.getProgress(holder);
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    int overall = Math.min(99, (queueIndex * 100 + holder.progress) / Math.max(1, exportQueue.size()));
                    progressBar.setProgress(overall);
                    progressLabel.setText("Exporting clip " + (queueIndex + 1) + " of " + exportQueue.size()
                            + " · " + holder.progress + "%");
                }
            } catch (RuntimeException ignored) {
                // Export may have completed between progress polls.
            }
            mainHandler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        loadProject();
        renderClipRows();
        updateSourceLabel();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(28));
        root.setBackgroundColor(0xFFF5F6FA);
        scroll.addView(root);
        setContentView(scroll);

        TextView title = text("Clip Studio", 28, 0xFF171827, true);
        root.addView(title, matchWrap());
        TextView subtitle = text("Batch-trim one video into separate clips", 14, 0xFF626579, false);
        LinearLayout.LayoutParams subtitleLp = matchWrap();
        subtitleLp.topMargin = dp(4);
        root.addView(subtitle, subtitleLp);

        TextView privacy = text("PRIVATE BY DESIGN  ·  FILES STAY ON THIS DEVICE", 10, 0xFF4B648D, true);
        privacy.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams privacyLp = matchWrap();
        privacyLp.topMargin = dp(18);
        root.addView(privacy, privacyLp);

        LinearLayout sourceCard = card();
        LinearLayout.LayoutParams cardLp = matchWrap();
        cardLp.topMargin = dp(10);
        root.addView(sourceCard, cardLp);
        sourceCard.addView(text("1. Choose your video", 17, 0xFF171827, true), matchWrap());
        sourceLabel = text("No video selected yet", 13, 0xFF626579, false);
        LinearLayout.LayoutParams sourceTextLp = matchWrap();
        sourceTextLp.topMargin = dp(8);
        sourceCard.addView(sourceLabel, sourceTextLp);
        chooseButton = button("Choose video file");
        LinearLayout.LayoutParams chooseLp = matchWrap();
        chooseLp.topMargin = dp(12);
        sourceCard.addView(chooseButton, chooseLp);
        chooseButton.setOnClickListener(v -> openVideoPicker());

        LinearLayout clipsCard = card();
        LinearLayout.LayoutParams clipsLp = matchWrap();
        clipsLp.topMargin = dp(14);
        root.addView(clipsCard, clipsLp);
        clipsCard.addView(text("2. Add clip ranges", 17, 0xFF171827, true), matchWrap());
        TextView hint = text("Use seconds (75), MM:SS (01:15), or HH:MM:SS (00:01:15). Each row becomes its own MP4.",
                12, 0xFF626579, false);
        LinearLayout.LayoutParams hintLp = matchWrap();
        hintLp.topMargin = dp(6);
        clipsCard.addView(hint, hintLp);
        clipContainer = new LinearLayout(this);
        clipContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = matchWrap();
        listLp.topMargin = dp(12);
        clipsCard.addView(clipContainer, listLp);
        addButton = button("+ Add another clip range");
        LinearLayout.LayoutParams addLp = matchWrap();
        addLp.topMargin = dp(10);
        clipsCard.addView(addButton, addLp);
        addButton.setOnClickListener(v -> addClipRow());

        LinearLayout exportCard = card();
        LinearLayout.LayoutParams exportLp = matchWrap();
        exportLp.topMargin = dp(14);
        root.addView(exportCard, exportLp);
        exportCard.addView(text("3. Export all clips", 17, 0xFF171827, true), matchWrap());
        TextView destination = text("Saved to Movies/Clip Studio on your phone. Exports run one by one.",
                12, 0xFF626579, false);
        LinearLayout.LayoutParams destLp = matchWrap();
        destLp.topMargin = dp(6);
        exportCard.addView(destination, destLp);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams progressLp = matchWrap();
        progressLp.topMargin = dp(14);
        exportCard.addView(progressBar, progressLp);
        progressLabel = text("Ready", 12, 0xFF626579, false);
        LinearLayout.LayoutParams progressTextLp = matchWrap();
        progressTextLp.topMargin = dp(6);
        exportCard.addView(progressLabel, progressTextLp);
        exportButton = button("Export all clips");
        LinearLayout.LayoutParams exportButtonLp = matchWrap();
        exportButtonLp.topMargin = dp(12);
        exportCard.addView(exportButton, exportButtonLp);
        exportButton.setOnClickListener(v -> beginBatchExport());

        statusLabel = text("Tip: save your ranges once. They remain here when you reopen the app.",
                12, 0xFF626579, false);
        LinearLayout.LayoutParams statusLp = matchWrap();
        statusLp.topMargin = dp(14);
        root.addView(statusLabel, statusLp);

        TextView rights = text("Only edit videos you own or are authorized to download and edit. This app does not fetch course videos or bypass access controls.",
                11, 0xFF777A89, false);
        LinearLayout.LayoutParams rightsLp = matchWrap();
        rightsLp.topMargin = dp(16);
        root.addView(rights, rightsLp);
    }

    private void openVideoPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_VIDEO);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_VIDEO || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri picked = data.getData();
        try {
            final int takeFlags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
            getContentResolver().takePersistableUriPermission(picked, takeFlags);
        } catch (SecurityException ignored) {
            // Some document providers grant only a temporary URI permission.
        }
        sourceUri = picked;
        sourceName = queryDisplayName(picked);
        updateSourceLabel();
        saveProject();
        statusLabel.setText("Video selected. Add your clip ranges, then export the batch.");
    }

    private String queryDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (RuntimeException ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return "Selected video";
    }

    private void updateSourceLabel() {
        sourceLabel.setText(sourceUri == null ? "No video selected yet" : sourceName + "\nSelected from your device");
    }

    private void addClipRow() {
        if (exporting) return;
        saveProject();
        int number = clipRows.size() + 1;
        ClipSpec spec = new ClipSpec("Clip " + String.format(Locale.US, "%02d", number), "00:00", "00:30");
        clipRows.add(createClipRow(spec));
        renderClipRowViews();
        saveProject();
    }

    private void renderClipRows() {
        if (clipRows.isEmpty()) {
            clipRows.add(createClipRow(new ClipSpec("Clip 01", "00:00", "00:30")));
        }
        renderClipRowViews();
    }

    private void renderClipRowViews() {
        clipContainer.removeAllViews();
        for (int i = 0; i < clipRows.size(); i++) {
            ClipRow row = clipRows.get(i);
            row.container.setBackground(roundRect(0xFFF6F7FC, 0xFFE5E7F0, 12));
            LinearLayout.LayoutParams rowLp = matchWrap();
            if (i > 0) rowLp.topMargin = dp(9);
            clipContainer.addView(row.container, rowLp);
        }
    }

    private ClipRow createClipRow(ClipSpec spec) {
        ClipRow row = new ClipRow();
        row.container = new LinearLayout(this);
        row.container.setOrientation(LinearLayout.VERTICAL);
        row.container.setPadding(dp(10), dp(10), dp(10), dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        row.container.addView(top, matchWrap());
        TextView rowNumber = text("CLIP " + String.format(Locale.US, "%02d", clipRows.size() + 1), 10, 0xFF626579, true);
        top.addView(rowNumber, new LinearLayout.LayoutParams(0, dp(24), 1));
        Button remove = new Button(this);
        remove.setText("Remove");
        remove.setTextSize(11);
        top.addView(remove, new LinearLayout.LayoutParams(dp(86), dp(36)));
        remove.setOnClickListener(v -> {
            if (exporting) return;
            saveProject();
            clipRows.remove(row);
            if (clipRows.isEmpty()) clipRows.add(createClipRow(new ClipSpec("Clip 01", "00:00", "00:30")));
            renderClipRowViews();
            saveProject();
        });

        row.name = field("Clip name", spec.name, InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams nameLp = matchWrap();
        nameLp.topMargin = dp(5);
        row.container.addView(row.name, nameLp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams timesLp = matchWrap();
        timesLp.topMargin = dp(5);
        row.container.addView(times, timesLp);
        row.start = field("Start (00:00)", spec.start, InputType.TYPE_CLASS_TEXT);
        row.end = field("End (00:30)", spec.end, InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(52), 1);
        times.addView(row.start, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(52), 1);
        half2.leftMargin = dp(8);
        times.addView(row.end, half2);

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { saveProject(); }
            @Override public void afterTextChanged(Editable s) {}
        };
        row.name.addTextChangedListener(watcher);
        row.start.addTextChangedListener(watcher);
        row.end.addTextChangedListener(watcher);
        return row;
    }

    private EditText field(String hint, String value, int inputType) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextSize(13);
        edit.setHint(hint);
        edit.setInputType(inputType);
        edit.setPadding(dp(10), dp(5), dp(10), dp(5));
        edit.setBackground(roundRect(0xFFFFFFFF, 0xFFDDE0EA, 8));
        edit.setText(value);
        return edit;
    }

    private void beginBatchExport() {
        if (exporting) return;
        if (sourceUri == null) {
            statusLabel.setText("Choose an authorized video file first.");
            return;
        }
        saveProject();
        exportQueue.clear();
        for (int i = 0; i < clipRows.size(); i++) {
            ClipRow row = clipRows.get(i);
            String name = row.name.getText().toString().trim();
            if (name.isEmpty()) name = "Clip " + (i + 1);
            String startText = row.start.getText().toString().trim();
            String endText = row.end.getText().toString().trim();
            try {
                long startMs = parseTimeMs(startText);
                long endMs = parseTimeMs(endText);
                if (startMs < 0 || endMs <= startMs) throw new IllegalArgumentException("End must be after start.");
                exportQueue.add(new ClipSpec(name, startText, endText, startMs, endMs));
            } catch (IllegalArgumentException ex) {
                statusLabel.setText("Clip " + (i + 1) + ": " + ex.getMessage());
                return;
            }
        }
        if (exportQueue.isEmpty()) {
            statusLabel.setText("Add at least one clip range.");
            return;
        }
        exporting = true;
        queueIndex = 0;
        completedCount = 0;
        failedCount = 0;
        exportStartedAt = System.currentTimeMillis();
        progressBar.setProgress(0);
        exportButton.setEnabled(false);
        addButton.setEnabled(false);
        chooseButton.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        statusLabel.setText("Batch started. Keep Clip Studio open until export finishes.");
        startNextExport();
    }

    private void startNextExport() {
        if (!exporting) return;
        if (queueIndex >= exportQueue.size()) {
            finishBatch();
            return;
        }
        ClipSpec clip = exportQueue.get(queueIndex);
        try {
            if (activeTempFile != null && activeTempFile.exists()) activeTempFile.delete();
            activeTempFile = new File(getCacheDir(), "clipstudio_" + System.currentTimeMillis() + ".mp4");
            MediaItem mediaItem = new MediaItem.Builder()
                    .setUri(sourceUri)
                    .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clip.startMs)
                            .setEndPositionMs(clip.endMs)
                            .build())
                    .build();
            EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
            activeTransformer = new Transformer.Builder(this)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(new Transformer.Listener() {
                        @Override public void onCompleted(Composition composition, ExportResult exportResult) {
                            mainHandler.post(() -> onClipExported(clip));
                        }
                        @Override public void onError(Composition composition, ExportResult exportResult, ExportException exportException) {
                            mainHandler.post(() -> onClipFailed(clip, exportException));
                        }
                    })
                    .build();
            activeTransformer.start(editedMediaItem, activeTempFile.getAbsolutePath());
            progressPolling = true;
            mainHandler.removeCallbacks(progressRunnable);
            mainHandler.post(progressRunnable);
            progressLabel.setText("Starting clip " + (queueIndex + 1) + " of " + exportQueue.size());
        } catch (Exception ex) {
            onClipFailed(clip, ex);
        }
    }

    private void onClipExported(ClipSpec clip) {
        mainHandler.removeCallbacks(progressRunnable);
        progressPolling = false;
        try {
            Uri saved = publishToMovies(activeTempFile, makeOutputName(clip, queueIndex + 1));
            if (saved == null) throw new IllegalStateException("Android could not save the exported file.");
            completedCount++;
        } catch (Exception ex) {
            failedCount++;
            statusLabel.setText("Could not save " + clip.name + ": " + safeMessage(ex));
        }
        cleanupCurrentExport();
        queueIndex++;
        progressBar.setProgress(Math.min(99, queueIndex * 100 / Math.max(1, exportQueue.size())));
        startNextExport();
    }

    private void onClipFailed(ClipSpec clip, Exception error) {
        mainHandler.removeCallbacks(progressRunnable);
        progressPolling = false;
        failedCount++;
        String message = safeMessage(error);
        statusLabel.setText("Skipped " + clip.name + ": " + message + " · Continuing with next range.");
        cleanupCurrentExport();
        queueIndex++;
        startNextExport();
    }

    private Uri publishToMovies(File file, String displayName) throws Exception {
        if (file == null || !file.exists() || file.length() == 0) throw new IllegalStateException("The exported video file is empty.");
        ContentResolver resolver = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Clip Studio");
        values.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri outputUri = resolver.insert(collection, values);
        if (outputUri == null) throw new IllegalStateException("Could not create a Movies/Clip Studio file.");
        boolean success = false;
        try (InputStream in = new FileInputStream(file); OutputStream out = resolver.openOutputStream(outputUri, "w")) {
            if (out == null) throw new IllegalStateException("Could not open the output file.");
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.flush();
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Video.Media.IS_PENDING, 0);
            resolver.update(outputUri, ready, null, null);
            success = true;
            return outputUri;
        } finally {
            if (!success) resolver.delete(outputUri, null, null);
        }
    }

    private String makeOutputName(ClipSpec clip, int number) {
        String base = sourceName == null ? "Video" : sourceName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String cleanBase = safeFilePart(base);
        String cleanClip = safeFilePart(clip.name);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(exportStartedAt));
        return cleanBase + "_" + String.format(Locale.US, "%02d", number) + "_" + cleanClip + "_" + stamp + ".mp4";
    }

    private String safeFilePart(String input) {
        String result = input == null ? "Clip" : input.replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("_+", "_");
        result = result.replaceAll("^_+|_+$", "");
        return result.isEmpty() ? "Clip" : result;
    }

    private void finishBatch() {
        exporting = false;
        mainHandler.removeCallbacks(progressRunnable);
        cleanupCurrentExport();
        exportButton.setEnabled(true);
        addButton.setEnabled(true);
        chooseButton.setEnabled(true);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        progressBar.setProgress(100);
        progressLabel.setText("Finished · " + completedCount + " saved · " + failedCount + " failed");
        statusLabel.setText("Batch complete. Open Movies/Clip Studio to find your separate MP4 clips.");
        saveProject();
    }

    private void cleanupCurrentExport() {
        activeTransformer = null;
        if (activeTempFile != null && activeTempFile.exists()) activeTempFile.delete();
        activeTempFile = null;
    }

    private long parseTimeMs(String value) {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("Enter a start and end time.");
        String text = value.trim();
        try {
            double seconds;
            if (text.contains(":")) {
                String[] parts = text.split(":", -1);
                if (parts.length == 2) {
                    long minutes = Long.parseLong(parts[0]);
                    double secs = Double.parseDouble(parts[1]);
                    if (minutes < 0 || secs < 0 || secs >= 60) throw new NumberFormatException();
                    seconds = minutes * 60.0 + secs;
                } else if (parts.length == 3) {
                    long hours = Long.parseLong(parts[0]);
                    long minutes = Long.parseLong(parts[1]);
                    double secs = Double.parseDouble(parts[2]);
                    if (hours < 0 || minutes < 0 || minutes >= 60 || secs < 0 || secs >= 60) throw new NumberFormatException();
                    seconds = hours * 3600.0 + minutes * 60.0 + secs;
                } else {
                    throw new NumberFormatException();
                }
            } else {
                seconds = Double.parseDouble(text);
            }
            if (seconds < 0 || seconds > 24 * 3600) throw new NumberFormatException();
            return Math.round(seconds * 1000.0);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Use seconds, MM:SS, or HH:MM:SS.");
        }
    }

    private void saveProject() {
        if (clipRows == null) return;
        try {
            JSONArray array = new JSONArray();
            for (ClipRow row : clipRows) {
                if (row.name == null || row.start == null || row.end == null) continue;
                JSONObject obj = new JSONObject();
                obj.put("name", row.name.getText().toString());
                obj.put("start", row.start.getText().toString());
                obj.put("end", row.end.getText().toString());
                array.put(obj);
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_URI, sourceUri == null ? "" : sourceUri.toString())
                    .putString(KEY_NAME, sourceName == null ? "" : sourceName)
                    .putString(KEY_CLIPS, array.toString())
                    .apply();
        } catch (Exception ignored) {
        }
    }

    private void loadProject() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String uriText = prefs.getString(KEY_URI, "");
        sourceName = prefs.getString(KEY_NAME, "");
        if (uriText != null && !uriText.isEmpty()) {
            try {
                sourceUri = Uri.parse(uriText);
                // Access is checked when the user starts an export; a revoked URI can be reselected.
            } catch (RuntimeException ignored) {
                sourceUri = null;
            }
        }
        clipRows.clear();
        String json = prefs.getString(KEY_CLIPS, "[]");
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                clipRows.add(createClipRow(new ClipSpec(obj.optString("name", "Clip " + (i + 1)),
                        obj.optString("start", "00:00"), obj.optString("end", "00:30"))));
            }
        } catch (Exception ignored) {
            clipRows.clear();
        }
    }

    private String safeMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.trim().isEmpty()) return ex.getClass().getSimpleName();
        return message.length() > 130 ? message.substring(0, 130) : message;
    }

    private LinearLayout card() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(14), dp(14), dp(14), dp(14));
        layout.setBackground(roundRect(0xFFFFFFFF, 0xFFE8EAF1, 16));
        return layout;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setTextColor(0xFFFFFFFF);
        button.setBackground(roundRect(0xFF625BFF, 0xFF625BFF, 12));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        return button;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private GradientDrawable roundRect(int fill, int stroke, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override protected void onDestroy() {
        mainHandler.removeCallbacks(progressRunnable);
        // Transformer work is intentionally not force-cancelled during normal UI teardown.
        super.onDestroy();
    }

    private static class ClipRow {
        LinearLayout container;
        EditText name;
        EditText start;
        EditText end;
    }

    private static class ClipSpec {
        final String name;
        final String start;
        final String end;
        long startMs;
        long endMs;
        ClipSpec(String name, String start, String end) {
            this.name = name;
            this.start = start;
            this.end = end;
        }
        ClipSpec(String name, String start, String end, long startMs, long endMs) {
            this(name, start, end);
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }
}
