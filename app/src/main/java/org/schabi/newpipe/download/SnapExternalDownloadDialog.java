package org.schabi.newpipe.download;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;
import androidx.preference.PreferenceManager;

import com.nononsenseapps.filepicker.Utils;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.settings.NewPipeSettings;
import org.schabi.newpipe.streams.io.NoFileManagerSafeGuard;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.FilePickerActivityHelper;
import org.schabi.newpipe.util.FilenameUtils;
import org.schabi.newpipe.util.ThemeHelper;

import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;
import us.shandian.giga.service.DownloadManagerService.DownloadManagerBinder;

public class SnapExternalDownloadDialog extends DialogFragment {
    private static final String ARG_TITLE = "arg_title";
    private static final String ARG_SOURCE = "arg_source";
    private static final String ARG_OPTIONS = "arg_options";

    private String pageTitle = "Video";
    private String sourceHost = "";
    private ArrayList<MediaOption> options = new ArrayList<>();
    private int selectedIdx = 0;

    private StoredDirectoryHelper mainStorageVideo;
    private StoredDirectoryHelper mainStorageAudio;
    private DownloadManager downloadManager;

    private GridLayout gridLayout;
    private TextView downloadBtn;

    private final ActivityResultLauncher<Intent> pickVideoFolderLauncher =
            registerForActivityResult(new StartActivityForResult(), this::onPickVideoFolderResult);
    private final ActivityResultLauncher<Intent> pickAudioFolderLauncher =
            registerForActivityResult(new StartActivityForResult(), this::onPickAudioFolderResult);

    public static SnapExternalDownloadDialog newInstance(
            @NonNull final String title,
            @NonNull final String sourceHost,
            @NonNull final ArrayList<MediaOption> options) {
        final SnapExternalDownloadDialog d = new SnapExternalDownloadDialog();
        final Bundle b = new Bundle();
        b.putString(ARG_TITLE, title);
        b.putString(ARG_SOURCE, sourceHost);
        b.putSerializable(ARG_OPTIONS, options);
        d.setArguments(b);
        return d;
    }

    @SuppressWarnings("unchecked")
    @Override
    public void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NO_TITLE, ThemeHelper.getDialogTheme(requireContext()));

        if (getArguments() != null) {
            pageTitle = getArguments().getString(ARG_TITLE, "Video");
            sourceHost = getArguments().getString(ARG_SOURCE, "");
            final Serializable ser = getArguments().getSerializable(ARG_OPTIONS);
            if (ser instanceof ArrayList<?>) {
                options = (ArrayList<MediaOption>) ser;
            }
        }
        options.sort((a, b) -> {
            final int q = Integer.compare(b.resolution, a.resolution);
            if (q != 0) {
                return q;
            }
            return Long.compare(b.sizeBytes, a.sizeBytes);
        });

        final Context ctx = requireContext();
        final Intent intent = new Intent(ctx, DownloadManagerService.class);
        ctx.startService(intent);
        ctx.bindService(intent, new ServiceConnection() {
            @Override
            public void onServiceConnected(final ComponentName name, final IBinder service) {
                if (!isAdded()) {
                    ctx.unbindService(this);
                    return;
                }
                final DownloadManagerBinder mgr = (DownloadManagerBinder) service;
                mainStorageAudio = mgr.getMainStorageAudio();
                mainStorageVideo = mgr.getMainStorageVideo();
                downloadManager = mgr.getDownloadManager();
                if (downloadBtn != null) {
                    downloadBtn.setEnabled(true);
                    downloadBtn.setAlpha(1.0f);
                }
                ctx.unbindService(this);
            }

            @Override
            public void onServiceDisconnected(final ComponentName name) {
            }
        }, Context.BIND_AUTO_CREATE);
    }

    @Override
    public void onStart() {
        super.onStart();
        final Dialog dialog = getDialog();
        if (dialog != null && dialog.getWindow() != null) {
            final Window w = dialog.getWindow();
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.getDecorView().setPadding(0, 0, 0, 0);
        }
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        final Context ctx = requireContext();
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);

        final int sheetBase = ContextCompat.getColor(ctx,
                isLight ? R.color.light_dialog_background_color
                        : R.color.dark_dialog_background_color);
        final int cardBase = ContextCompat.getColor(ctx,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);
        final int sheetBg = blendColors(sheetBase, accent, 0.03f);
        final int previewBg = blendColors(cardBase, accent, 0.05f);
        final int textPrimary = isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6");
        final int textSec = isLight ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF");

        final LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding((int) dp(16), (int) dp(10), (int) dp(16), (int) dp(16));
        final float r = dp(24);
        final GradientDrawable sheetGd = new GradientDrawable();
        sheetGd.setColor(sheetBg);
        sheetGd.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        root.setBackground(sheetGd);

        final View handle = new View(ctx);
        final LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                (int) dp(40), (int) dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = (int) dp(12);
        handle.setLayoutParams(hLp);
        handle.setBackground(rounded(Color.parseColor("#44888888"), dp(2)));
        root.addView(handle);

        final TextView header = new TextView(ctx);
        header.setText("Download video as");
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        header.setTypeface(null, Typeface.BOLD);
        header.setTextColor(textPrimary);
        header.setPadding(0, 0, 0, (int) dp(10));
        root.addView(header);

        final LinearLayout infoCard = new LinearLayout(ctx);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackground(rounded(previewBg, dp(14)));
        infoCard.setPadding((int) dp(12), (int) dp(10), (int) dp(12), (int) dp(10));
        final LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        icLp.bottomMargin = (int) dp(12);
        infoCard.setLayoutParams(icLp);

        final TextView titleTv = new TextView(ctx);
        titleTv.setText(pageTitle);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setTextColor(textPrimary);
        infoCard.addView(titleTv);

        if (!TextUtils.isEmpty(sourceHost)) {
            final TextView hostTv = new TextView(ctx);
            hostTv.setText(sourceHost + " • " + options.size() + " format(s)");
            hostTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            hostTv.setTextColor(textSec);
            hostTv.setPadding(0, (int) dp(4), 0, 0);
            infoCard.addView(hostTv);
        }
        root.addView(infoCard);

        final ScrollView scroll = new ScrollView(ctx);
        final LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.bottomMargin = (int) dp(14);
        scroll.setLayoutParams(scLp);

        gridLayout = new GridLayout(ctx);
        gridLayout.setColumnCount(2);
        scroll.addView(gridLayout);
        root.addView(scroll);

        rebuildGrid();

        downloadBtn = new TextView(ctx);
        downloadBtn.setText("⬇  Download");
        downloadBtn.setTextColor(Color.WHITE);
        downloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        downloadBtn.setTypeface(null, Typeface.BOLD);
        downloadBtn.setGravity(Gravity.CENTER);
        downloadBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(50)));
        downloadBtn.setBackground(rounded(accent, dp(14)));
        downloadBtn.setEnabled(downloadManager != null);
        downloadBtn.setAlpha(downloadManager != null ? 1.0f : 0.5f);
        downloadBtn.setOnClickListener(v -> startSelectedDownload());
        root.addView(downloadBtn);

        return root;
    }

    private void rebuildGrid() {
        if (gridLayout == null || getContext() == null) {
            return;
        }
        gridLayout.removeAllViews();
        final Context ctx = requireContext();
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final int baseCard = ContextCompat.getColor(ctx,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);
        final int m = (int) dp(4);

        for (int i = 0; i < options.size(); i++) {
            final int idx = i;
            final MediaOption opt = options.get(i);
            final boolean isSel = i == selectedIdx;

            final int bg = isSel ? accent : blendColors(baseCard, accent, 0.05f);
            final int pText = isSel ? Color.WHITE
                    : (isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6"));
            final int sText = isSel ? Color.parseColor("#F3F4F6")
                    : (isLight ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF"));

            final LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(bg, dp(12)));
            card.setPadding((int) dp(12), (int) dp(10), (int) dp(12), (int) dp(10));

            final TextView topTv = new TextView(ctx);
            final String qLabel = opt.resolution > 0 ? opt.resolution + "p" : "HD";
            final String fmtLabel = opt.mime.contains("webm") ? "WEBM"
                    : (opt.mime.contains("mpeg") ? "MP3"
                    : (opt.mime.startsWith("audio/") ? "M4A" : "MP4"));
            topTv.setText(qLabel + " • " + fmtLabel);
            topTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            topTv.setTypeface(null, Typeface.BOLD);
            topTv.setTextColor(pText);
            card.addView(topTv);

            final TextView subTv = new TextView(ctx);
            subTv.setText(opt.sizeBytes > 0 ? formatBytes(opt.sizeBytes) : "Direct Stream");
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            subTv.setTextColor(sText);
            subTv.setPadding(0, (int) dp(4), 0, 0);
            card.addView(subTv);

            final GridLayout.LayoutParams glp = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED),
                    GridLayout.spec(GridLayout.UNDEFINED, 1f));
            glp.width = 0;
            glp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            glp.setMargins(m, m, m, m);
            card.setLayoutParams(glp);

            card.setOnClickListener(v -> {
                selectedIdx = idx;
                rebuildGrid();
            });
            gridLayout.addView(card);
        }
    }

    private void startSelectedDownload() {
        if (options.isEmpty() || selectedIdx < 0 || selectedIdx >= options.size()) {
            return;
        }
        final Context ctx = requireContext();
        final MediaOption opt = options.get(selectedIdx);
        final boolean isAudio = opt.mime.startsWith("audio/");
        final char kind = isAudio ? 'a' : 'v';
        final StoredDirectoryHelper dir = isAudio ? mainStorageAudio : mainStorageVideo;

        if (dir == null
                || dir.isDirect() == NewPipeSettings.useStorageAccessFramework(ctx)
                || dir.isInvalidSafStorage()) {
            Toast.makeText(ctx, getString(R.string.no_dir_yet), Toast.LENGTH_LONG).show();
            NoFileManagerSafeGuard.launchSafe(
                    isAudio ? pickAudioFolderLauncher : pickVideoFolderLauncher,
                    StoredDirectoryHelper.getPicker(ctx), "SnapExternal", ctx);
            return;
        }

        final String ext = opt.mime.contains("mpeg") ? "mp3"
                : (opt.mime.contains("mp4") && isAudio ? "m4a"
                : (opt.mime.contains("webm") ? "webm" : "mp4"));
        final String resTag = opt.resolution > 0 ? "_" + opt.resolution + "p" : "";
        final String safeName = FilenameUtils.createFilename(ctx, pageTitle) + resTag + "." + ext;

        if (!dir.mkdirs()) {
            Toast.makeText(ctx, R.string.error_path_creation, Toast.LENGTH_SHORT).show();
            return;
        }
        final StoredFileHelper out = dir.createUniqueFile(safeName, opt.mime);
        if (out == null || !out.canWrite()) {
            Toast.makeText(ctx, R.string.error_file_creation, Toast.LENGTH_SHORT).show();
            return;
        }

        final int threads = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(getString(R.string.default_download_threads), 6);
        DownloadManagerService.startMission(ctx, new String[]{opt.url}, out, kind, threads,
                null, null, null, opt.sizeBytes, new ArrayList<>());
        Toast.makeText(ctx, getString(R.string.download_has_started), Toast.LENGTH_SHORT).show();
        dismiss();
    }

    private void onPickVideoFolderResult(final ActivityResult res) {
        onPickFolderResult(res, getString(R.string.download_path_video_key),
                DownloadManager.TAG_VIDEO, false);
    }

    private void onPickAudioFolderResult(final ActivityResult res) {
        onPickFolderResult(res, getString(R.string.download_path_audio_key),
                DownloadManager.TAG_AUDIO, true);
    }

    private void onPickFolderResult(@NonNull final ActivityResult result,
                                    final String key,
                                    final String tag,
                                    final boolean isAudio) {
        if (result.getResultCode() != Activity.RESULT_OK
                || result.getData() == null
                || result.getData().getData() == null) {
            return;
        }
        final Context ctx = requireContext();
        Uri uri = result.getData().getData();
        if (FilePickerActivityHelper.isOwnFileUri(ctx, uri)) {
            uri = Uri.fromFile(Utils.getFileForUri(uri));
        } else {
            ctx.grantUriPermission(ctx.getPackageName(), uri,
                    StoredDirectoryHelper.PERMISSION_FLAGS);
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(key,
                uri.toString()).apply();
        try {
            final StoredDirectoryHelper dir = new StoredDirectoryHelper(ctx, uri, tag);
            if (isAudio) {
                mainStorageAudio = dir;
            } else {
                mainStorageVideo = dir;
            }
            startSelectedDownload();
        } catch (final IOException ignored) {
        }
    }

    private int getAccentColor() {
        final SharedPreferences prefs =
                PreferenceManager.getDefaultSharedPreferences(requireContext());
        final String hex = prefs.getString(MainActivity.PREF_ACCENT_COLOR,
                MainActivity.DEFAULT_ACCENT_HEX);
        try {
            return Color.parseColor(hex);
        } catch (final Exception e) {
            return Color.parseColor(MainActivity.DEFAULT_ACCENT_HEX);
        }
    }

    private static int blendColors(final int base, final int tint, final float ratio) {
        final float inv = 1f - ratio;
        final int r = Math.round(Color.red(base) * inv + Color.red(tint) * ratio);
        final int g = Math.round(Color.green(base) * inv + Color.green(tint) * ratio);
        final int b = Math.round(Color.blue(base) * inv + Color.blue(tint) * ratio);
        return Color.rgb(r, g, b);
    }

    private GradientDrawable rounded(final int color, final float r) {
        final GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(r);
        return gd;
    }

    private float dp(final float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                requireContext().getResources().getDisplayMetrics());
    }

    private static String formatBytes(final long bytes) {
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    public static final class MediaOption implements Serializable {
        public final String url;
        public final String mime;
        public final int resolution;
        public long sizeBytes;

        public MediaOption(final String url, final String mime, final int resolution,
                           final long sizeBytes) {
            this.url = url;
            this.mime = mime;
            this.resolution = resolution;
            this.sizeBytes = sizeBytes;
        }
    }
}
