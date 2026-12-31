package org.schabi.newpipe.download;

import static org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP;
import static org.schabi.newpipe.util.ListHelper.getStreamsOfSpecifiedDelivery;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.IBinder;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.collection.SparseArrayCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.fragment.app.DialogFragment;
import androidx.preference.PreferenceManager;

import com.evernote.android.state.State;
import com.livefront.bridge.Bridge;
import com.nononsenseapps.filepicker.Utils;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.DownloadDialogBinding;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.settings.NewPipeSettings;
import org.schabi.newpipe.streams.io.NoFileManagerSafeGuard;
import org.schabi.newpipe.streams.io.SharpStream;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.AudioTrackAdapter;
import org.schabi.newpipe.util.AudioTrackAdapter.AudioTracksWrapper;
import org.schabi.newpipe.util.FilePickerActivityHelper;
import org.schabi.newpipe.util.FilenameUtils;
import org.schabi.newpipe.util.ListHelper;
import org.schabi.newpipe.util.PermissionHelper;
import org.schabi.newpipe.util.SecondaryStreamHelper;
import org.schabi.newpipe.util.SimpleOnSeekBarChangeListener;
import org.schabi.newpipe.util.StreamItemAdapter.StreamInfoWrapper;
import org.schabi.newpipe.util.ThemeHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import us.shandian.giga.get.MissionRecoveryInfo;
import us.shandian.giga.postprocessing.Postprocessing;
import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;
import us.shandian.giga.service.DownloadManagerService.DownloadManagerBinder;
import us.shandian.giga.service.MissionState;

public class DownloadDialog extends DialogFragment implements AdapterView.OnItemSelectedListener {
    private static final String TAG = "DialogFragment";
    private static final int BADGE_GREEN = Color.parseColor("#1FA968");

    @State
    StreamInfo currentInfo;
    @State
    StreamInfoWrapper<VideoStream> wrappedVideoStreams;
    @State
    StreamInfoWrapper<SubtitlesStream> wrappedSubtitleStreams;
    @State
    AudioTracksWrapper wrappedAudioTracks;
    @State
    int selectedAudioTrackIndex;
    @State
    int selectedVideoIndex = 0;
    @State
    int selectedAudioIndex = 0;
    @State
    int selectedSubtitleIndex = 0;
    @State
    char selectedKind = 'v';
    @State
    String selectedCodecFilter = "All";

    private StoredDirectoryHelper mainStorageAudio = null;
    private StoredDirectoryHelper mainStorageVideo = null;
    private DownloadManager downloadManager = null;
    private Context context = null;
    private boolean askForSavePath;

    private AudioTrackAdapter audioTrackAdapter;
    private SparseArrayCompat<SecondaryStreamHelper<AudioStream>> videoSecondaryStreams =
            new SparseArrayCompat<>(4);

    private final CompositeDisposable disposables = new CompositeDisposable();
    private DownloadDialogBinding dialogBinding;
    private SharedPreferences prefs;

    private String filenameTmp;
    private String mimeTmp;

    private final ActivityResultLauncher<Intent> requestDownloadSaveAsLauncher =
            registerForActivityResult(
                    new StartActivityForResult(), this::requestDownloadSaveAsResult);
    private final ActivityResultLauncher<Intent> requestDownloadPickAudioFolderLauncher =
            registerForActivityResult(
                    new StartActivityForResult(), this::requestDownloadPickAudioFolderResult);
    private final ActivityResultLauncher<Intent> requestDownloadPickVideoFolderLauncher =
            registerForActivityResult(
                    new StartActivityForResult(), this::requestDownloadPickVideoFolderResult);

    public DownloadDialog() {
    }

    public DownloadDialog(@NonNull final Context context, @NonNull final StreamInfo info) {
        this.currentInfo = info;

        final List<AudioStream> audioStreams =
                getStreamsOfSpecifiedDelivery(info.getAudioStreams(), PROGRESSIVE_HTTP);
        final List<List<AudioStream>> groupedAudioStreams =
                ListHelper.getGroupedAudioStreams(context, audioStreams);
        this.wrappedAudioTracks = new AudioTracksWrapper(groupedAudioStreams, context);
        this.selectedAudioTrackIndex =
                ListHelper.getDefaultAudioTrackGroup(context, groupedAudioStreams);

        final List<VideoStream> videoStreams = collectAllVideoStreams(
                getStreamsOfSpecifiedDelivery(info.getVideoStreams(), PROGRESSIVE_HTTP),
                getStreamsOfSpecifiedDelivery(info.getVideoOnlyStreams(), PROGRESSIVE_HTTP),
                wrappedAudioTracks.size() > 1
        );

        this.wrappedVideoStreams = new StreamInfoWrapper<>(videoStreams, context);
        this.wrappedSubtitleStreams = new StreamInfoWrapper<>(
                getStreamsOfSpecifiedDelivery(info.getSubtitles(), PROGRESSIVE_HTTP), context);

        this.selectedVideoIndex = Math.max(0,
                ListHelper.getDefaultResolutionIndex(context, videoStreams));
        this.selectedKind = videoStreams.isEmpty() ? 'a' : 'v';
    }

    private int getAccentColor() {
        final String hex = prefs != null
                ? prefs.getString(MainActivity.PREF_ACCENT_COLOR, MainActivity.DEFAULT_ACCENT_HEX)
                : MainActivity.DEFAULT_ACCENT_HEX;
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

    private static List<VideoStream> collectAllVideoStreams(
            @NonNull final List<VideoStream> muxedStreams,
            @NonNull final List<VideoStream> videoOnlyStreams,
            final boolean preferVideoOnly) {
        final Map<String, VideoStream> unique = new LinkedHashMap<>();
        final List<VideoStream> first = preferVideoOnly ? videoOnlyStreams : muxedStreams;
        final List<VideoStream> second = preferVideoOnly ? muxedStreams : videoOnlyStreams;

        addUniqueStreams(unique, first);
        addUniqueStreams(unique, second);

        final List<VideoStream> sorted = new ArrayList<>(unique.values());
        sorted.sort((a, b) -> {
            final int hCmp = Integer.compare(parseHeight(a), parseHeight(b));
            if (hCmp != 0) {
                return hCmp;
            }
            final int fpsCmp = Integer.compare(a.getFps(), b.getFps());
            if (fpsCmp != 0) {
                return fpsCmp;
            }
            final boolean aMp4 = a.getFormat() == MediaFormat.MPEG_4;
            final boolean bMp4 = b.getFormat() == MediaFormat.MPEG_4;
            if (aMp4 != bMp4) {
                return aMp4 ? -1 : 1;
            }
            return Integer.compare(a.getBitrate(), b.getBitrate());
        });
        return sorted;
    }

    private static void addUniqueStreams(@NonNull final Map<String, VideoStream> map,
                                         @NonNull final List<VideoStream> streams) {
        for (final VideoStream s : streams) {
            if (s == null) {
                continue;
            }
            final String fmt = s.getFormat() != null ? s.getFormat().getName() : "UNK";
            final String codec = s.getCodec() != null ? s.getCodec() : "";
            final String key = s.getResolution() + "|" + s.getFps() + "|" + fmt + "|" + codec;
            if (!map.containsKey(key)) {
                map.put(key, s);
            }
        }
    }

    private static int parseHeight(@NonNull final VideoStream stream) {
        final String res = stream.getResolution();
        if (res != null) {
            final StringBuilder digits = new StringBuilder();
            for (int i = 0; i < res.length(); i++) {
                final char c = res.charAt(i);
                if (Character.isDigit(c)) {
                    digits.append(c);
                } else if (digits.length() > 0) {
                    break;
                }
            }
            if (digits.length() > 0) {
                try {
                    return Integer.parseInt(digits.toString());
                } catch (final NumberFormatException ignored) {
                }
            }
        }
        return stream.getHeight();
    }

    @Override
    public void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (!PermissionHelper.checkStoragePermissions(getActivity(),
                PermissionHelper.DOWNLOAD_DIALOG_REQUEST_CODE)) {
            dismiss();
            return;
        }

        context = getContext();
        setStyle(STYLE_NO_TITLE, ThemeHelper.getDialogTheme(context));
        Bridge.restoreInstanceState(this, savedInstanceState);

        this.audioTrackAdapter = new AudioTrackAdapter(wrappedAudioTracks);
        updateSecondaryStreams();

        final Intent intent = new Intent(context, DownloadManagerService.class);
        context.startService(intent);

        context.bindService(intent, new ServiceConnection() {
            @Override
            public void onServiceConnected(final ComponentName cname, final IBinder service) {
                if (!isAdded() || dialogBinding == null) {
                    context.unbindService(this);
                    return;
                }
                final DownloadManagerBinder mgr = (DownloadManagerBinder) service;
                mainStorageAudio = mgr.getMainStorageAudio();
                mainStorageVideo = mgr.getMainStorageVideo();
                downloadManager = mgr.getDownloadManager();
                askForSavePath = mgr.askForSavePath();
                setDownloadButtonsEnabled(true);
                context.unbindService(this);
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
            final Window window = dialog.getWindow();
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.getDecorView().setPadding(0, 0, 0, 0);
        }
    }

    private void updateSecondaryStreams() {
        final StreamInfoWrapper<AudioStream> audioStreams = getWrappedAudioStreams();
        final var secondaryStreams = new SparseArrayCompat<SecondaryStreamHelper<AudioStream>>(4);
        final List<VideoStream> videoStreams = wrappedVideoStreams.getStreamsList();
        wrappedVideoStreams.resetInfo();

        for (int i = 0; i < videoStreams.size(); i++) {
            if (!videoStreams.get(i).isVideoOnly()) {
                continue;
            }
            final AudioStream audioStream = SecondaryStreamHelper.getAudioStreamFor(
                    context, audioStreams.getStreamsList(), videoStreams.get(i));
            if (audioStream != null) {
                secondaryStreams.append(i, new SecondaryStreamHelper<>(audioStreams, audioStream));
            }
        }
        this.videoSecondaryStreams = secondaryStreams;
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             final ViewGroup container,
                             final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.download_dialog, container);
    }

    @Override
    public void onViewCreated(@NonNull final View view,
                              @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        dialogBinding = DownloadDialogBinding.bind(view);
        if (context == null) {
            return;
        }

        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());

        applySheetThemeStyling();
        setupPreviewHeader();

        dialogBinding.fileName.setText(FilenameUtils.createFilename(context,
                currentInfo.getName()));

        final List<AudioStream> audioList = getWrappedAudioStreams().getStreamsList();
        selectedAudioIndex = Math.max(0, ListHelper.getDefaultAudioFormat(context, audioList));
        selectedSubtitleIndex = getSubtitleIndexBy(wrappedSubtitleStreams.getStreamsList());

        if (wrappedVideoStreams.getStreamsList().isEmpty() && !audioList.isEmpty()) {
            selectedKind = 'a';
        } else if (wrappedVideoStreams.getStreamsList().isEmpty() && audioList.isEmpty()) {
            Toast.makeText(context, R.string.no_streams_available_download, Toast.LENGTH_SHORT)
                    .show();
            dismiss();
            return;
        }

        if (wrappedAudioTracks.size() > 1) {
            dialogBinding.audioTrackSpinner.setAdapter(audioTrackAdapter);
            dialogBinding.audioTrackSpinner.setSelection(selectedAudioTrackIndex);
            dialogBinding.audioTrackSpinner.setOnItemSelectedListener(this);
            dialogBinding.audioTrackSpinner.setVisibility(View.VISIBLE);
        } else {
            dialogBinding.audioTrackSpinner.setVisibility(View.GONE);
        }

        final int threads = prefs.getInt(getString(R.string.default_download_threads), 6);
        dialogBinding.threadsCount.setText(String.valueOf(threads));
        dialogBinding.threads.setProgress(Math.max(0, threads - 1));
        dialogBinding.threads.setOnSeekBarChangeListener(new SimpleOnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(@NonNull final SeekBar seekbar,
                                          final int progress,
                                          final boolean fromUser) {
                final int newProgress = progress + 1;
                prefs.edit().putInt(getString(R.string.default_download_threads), newProgress)
                        .apply();
                dialogBinding.threadsCount.setText(String.valueOf(newProgress));
            }
        });

        setupControls();
        rebuildCodecChips();
        rebuildGrids();
        setDownloadButtonsEnabled(downloadManager != null);
        fetchStreamsSize();
    }

    private void applySheetThemeStyling() {
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(context);
        final int sheetBase = ContextCompat.getColor(context,
                isLight ? R.color.light_dialog_background_color
                        : R.color.dark_dialog_background_color);
        final int cardBase = ContextCompat.getColor(context,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);
        final int sheetBgColor = blendColors(sheetBase, accent, isLight ? 0.03f : 0.04f);
        final int cardBgColor = blendColors(cardBase, accent, isLight ? 0.05f : 0.06f);

        final float topRadius = dpToPx(24);
        final GradientDrawable sheetDrawable = new GradientDrawable();
        sheetDrawable.setColor(sheetBgColor);
        sheetDrawable.setCornerRadii(new float[]{
                topRadius, topRadius, topRadius, topRadius, 0f, 0f, 0f, 0f
        });
        dialogBinding.snapSheetRoot.setBackground(sheetDrawable);

        dialogBinding.snapPreviewCard.setCardBackgroundColor(cardBgColor);
        dialogBinding.snapOptionsPanel.setBackground(roundedDrawable(cardBgColor, dpToPx(14)));
        dialogBinding.snapBtnThumb.setBackground(roundedDrawable(cardBgColor, dpToPx(10)));
        dialogBinding.snapBtnSub.setBackground(roundedDrawable(cardBgColor, dpToPx(10)));
        dialogBinding.snapTuneBtn.setBackground(roundedDrawable(cardBgColor, dpToPx(14)));
        dialogBinding.snapDownloadBtn.setBackground(roundedDrawable(accent, dpToPx(14)));
    }

    private void setupPreviewHeader() {
        if (dialogBinding == null || currentInfo == null) {
            return;
        }
        dialogBinding.snapVideoTitle.setText(currentInfo.getName());

        final StringBuilder sub = new StringBuilder();
        if (currentInfo.getDuration() > 0) {
            sub.append(formatDuration(currentInfo.getDuration())).append(" • ");
        }
        if (!TextUtils.isEmpty(currentInfo.getUploaderName())) {
            sub.append(currentInfo.getUploaderName());
        }
        dialogBinding.snapChannelText.setText(sub.toString());

        final String thumbUrl = pickBestThumbnailUrl(currentInfo.getThumbnails());
        if (thumbUrl != null) {
            loadThumbnailAsync(thumbUrl);
        }

        final boolean hasSubs = !wrappedSubtitleStreams.getStreamsList().isEmpty();
        dialogBinding.snapBtnSub.setVisibility(hasSubs ? View.VISIBLE : View.GONE);
        dialogBinding.snapBtnThumb.setVisibility(thumbUrl != null ? View.VISIBLE : View.GONE);
    }

    private void setupControls() {
        dialogBinding.snapDownloadBtn.setOnClickListener(v -> {
            if (downloadManager != null) {
                prepareSelectedDownload();
            }
        });

        dialogBinding.snapTuneBtn.setOnClickListener(v -> {
            final boolean show = dialogBinding.snapOptionsPanel.getVisibility() != View.VISIBLE;
            dialogBinding.snapOptionsPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        });

        dialogBinding.snapBtnThumb.setOnClickListener(v -> saveThumbnailCover());
        dialogBinding.snapBtnSub.setOnClickListener(v -> showSubtitlePickerDialog());
    }

    private void setDownloadButtonsEnabled(final boolean enabled) {
        if (dialogBinding == null) {
            return;
        }
        dialogBinding.snapDownloadBtn.setEnabled(enabled);
        dialogBinding.snapDownloadBtn.setAlpha(enabled ? 1.0f : 0.5f);
    }

    private void rebuildCodecChips() {
        if (dialogBinding == null) {
            return;
        }
        dialogBinding.snapCodecBar.removeAllViews();

        final Set<String> codecs = new LinkedHashSet<>();
        codecs.add("All");
        for (final VideoStream vs : wrappedVideoStreams.getStreamsList()) {
            codecs.add(shortCodecTag(vs.getCodec(), vs.getFormat()));
        }

        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(context);
        final int unselectedBg = isLight
                ? Color.argb(20, Color.red(accent), Color.green(accent), Color.blue(accent))
                : Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent));
        final int unselectedText = isLight ? Color.parseColor("#1F2937") : Color.parseColor("#E5E7EB");

        for (final String codec : codecs) {
            final boolean isSelected = codec.equals(selectedCodecFilter);
            final TextView chip = new TextView(context);
            chip.setText(codec);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setTypeface(null, Typeface.BOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding((int) dpToPx(16), (int) dpToPx(8), (int) dpToPx(16), (int) dpToPx(8));
            chip.setTextColor(isSelected ? Color.WHITE : unselectedText);
            chip.setBackground(roundedDrawable(isSelected ? accent : unselectedBg, dpToPx(20)));

            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd((int) dpToPx(8));
            chip.setLayoutParams(lp);

            chip.setOnClickListener(v -> {
                if (!codec.equals(selectedCodecFilter)) {
                    selectedCodecFilter = codec;
                    rebuildCodecChips();
                    rebuildGrids();
                }
            });

            dialogBinding.snapCodecBar.addView(chip);
        }
    }

    private void rebuildGrids() {
        if (dialogBinding == null || context == null) {
            return;
        }

        final List<VideoStream> allVideos = wrappedVideoStreams.getStreamsList();
        final List<Integer> visibleVideoIndices = new ArrayList<>();
        for (int i = 0; i < allVideos.size(); i++) {
            final String tag = shortCodecTag(allVideos.get(i).getCodec(), allVideos.get(i).getFormat());
            if ("All".equals(selectedCodecFilter) || selectedCodecFilter.equals(tag)) {
                visibleVideoIndices.add(i);
            }
        }

        if (selectedKind == 'v' && !visibleVideoIndices.isEmpty()
                && !visibleVideoIndices.contains(selectedVideoIndex)) {
            selectedVideoIndex = visibleVideoIndices.get(visibleVideoIndices.size() - 1);
        }

        dialogBinding.snapVideoGrid.removeAllViews();
        final boolean hasVideos = !visibleVideoIndices.isEmpty();
        dialogBinding.snapVideoSectionHeader.setVisibility(hasVideos ? View.VISIBLE : View.GONE);
        dialogBinding.snapVideoGrid.setVisibility(hasVideos ? View.VISIBLE : View.GONE);
        dialogBinding.snapVideoCount.setText(String.valueOf(visibleVideoIndices.size()));

        final int marginPx = (int) dpToPx(4);
        for (final int realIdx : visibleVideoIndices) {
            final VideoStream vs = allVideos.get(realIdx);
            final boolean isSelected = selectedKind == 'v' && selectedVideoIndex == realIdx;
            final View card = buildVideoFormatCard(vs, realIdx, isSelected);

            final GridLayout.LayoutParams glp = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED),
                    GridLayout.spec(GridLayout.UNDEFINED, 1f));
            glp.width = 0;
            glp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            glp.setMargins(marginPx, marginPx, marginPx, marginPx);
            card.setLayoutParams(glp);
            dialogBinding.snapVideoGrid.addView(card);
        }

        final List<AudioStream> allAudio = getWrappedAudioStreams().getStreamsList();
        dialogBinding.snapAudioGrid.removeAllViews();
        final boolean hasAudio = !allAudio.isEmpty();
        dialogBinding.snapAudioSectionHeader.setVisibility(hasAudio ? View.VISIBLE : View.GONE);
        dialogBinding.snapAudioGrid.setVisibility(hasAudio ? View.VISIBLE : View.GONE);
        dialogBinding.snapAudioCount.setText(String.valueOf(allAudio.size()));

        for (int i = 0; i < allAudio.size(); i++) {
            final AudioStream as = allAudio.get(i);
            final boolean isSelected = selectedKind == 'a' && selectedAudioIndex == i;
            final View card = buildAudioFormatCard(as, i, isSelected, i == allAudio.size() - 1);

            final GridLayout.LayoutParams glp = new GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED),
                    GridLayout.spec(GridLayout.UNDEFINED, 1f));
            glp.width = 0;
            glp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            glp.setMargins(marginPx, marginPx, marginPx, marginPx);
            card.setLayoutParams(glp);
            dialogBinding.snapAudioGrid.addView(card);
        }
    }

    private View buildVideoFormatCard(@NonNull final VideoStream vs,
                                      final int realIdx,
                                      final boolean isSelected) {
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(context);
        final int baseCard = ContextCompat.getColor(context,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);
        final int cardBg = isSelected ? accent : blendColors(baseCard, accent, 0.05f);
        final int primaryText = isSelected ? Color.WHITE
                : (isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6"));
        final int secondaryText = isSelected ? Color.parseColor("#F3F4F6")
                : (isLight ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF"));
        final int badgeBg = isSelected ? Color.parseColor("#38FFFFFF")
                : (isLight ? Color.parseColor("#14000000") : Color.parseColor("#22FFFFFF"));

        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedDrawable(cardBg, dpToPx(12)));
        card.setPadding((int) dpToPx(10), (int) dpToPx(10), (int) dpToPx(10), (int) dpToPx(10));

        final LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView resView = new TextView(context);
        resView.setText(vs.getResolution() + (vs.getFps() > 30 ? " " + vs.getFps() : ""));
        resView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        resView.setTypeface(null, Typeface.BOLD);
        resView.setTextColor(primaryText);
        resView.setMaxLines(1);
        resView.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(resView);

        final TextView badge = new TextView(context);
        badge.setText(compactBadge(vs.getCodec(), vs.getFormat()));
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setTextColor(isSelected ? Color.WHITE : secondaryText);
        badge.setBackground(roundedDrawable(badgeBg, dpToPx(5)));
        badge.setPadding((int) dpToPx(5), (int) dpToPx(2), (int) dpToPx(5), (int) dpToPx(2));
        topRow.addView(badge);

        card.addView(topRow);

        final TextView sizeView = new TextView(context);
        final long exactBytes = getTotalVideoBytes(realIdx);
        final String fmtSuffix = vs.getFormat() != null ? vs.getFormat().getName() : "";
        final String sizeStr;
        if (exactBytes > 0) {
            sizeStr = formatBytes(exactBytes);
        } else {
            final long estBytes = estimateVideoBytes(vs, realIdx);
            sizeStr = estBytes > 0 ? "~" + formatBytes(estBytes) : fmtSuffix;
        }
        sizeView.setText(sizeStr);
        sizeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sizeView.setTextColor(secondaryText);
        sizeView.setPadding(0, (int) dpToPx(4), 0, 0);
        card.addView(sizeView);

        card.setOnClickListener(v -> {
            selectedKind = 'v';
            selectedVideoIndex = realIdx;
            rebuildGrids();
        });

        return card;
    }

    private View buildAudioFormatCard(@NonNull final AudioStream as,
                                      final int idx,
                                      final boolean isSelected,
                                      final boolean isLastBest) {
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(context);
        final int baseCard = ContextCompat.getColor(context,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);
        final int cardBg = isSelected ? accent : blendColors(baseCard, accent, 0.05f);
        final int primaryText = isSelected ? Color.WHITE
                : (isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6"));
        final int secondaryText = isSelected ? Color.parseColor("#F3F4F6")
                : (isLight ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF"));

        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedDrawable(cardBg, dpToPx(12)));
        card.setPadding((int) dpToPx(11), (int) dpToPx(10), (int) dpToPx(11), (int) dpToPx(10));

        final LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        final MediaFormat fmt = as.getFormat();
        final String fmtLabel = fmt == MediaFormat.M4A ? "M4A"
                : (fmt == MediaFormat.WEBMA_OPUS ? "OPUS"
                : (fmt != null ? fmt.getName() : "AUDIO"));
        final String kbps = as.getAverageBitrate() > 0 ? " • " + as.getAverageBitrate() + " kbps" : "";

        final TextView titleView = new TextView(context);
        titleView.setText(fmtLabel + kbps);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setTextColor(primaryText);
        titleView.setMaxLines(1);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(titleView);

        final String tagLabel = isLastBest || as.getAverageBitrate() >= 120 ? "BEST"
                : (as.getAverageBitrate() >= 96 ? "HQ" : "LITE");
        final int tagBg = isSelected ? Color.parseColor("#38FFFFFF")
                : ("BEST".equals(tagLabel) ? Color.parseColor("#241FA968")
                : (isLight ? Color.parseColor("#14000000") : Color.parseColor("#22FFFFFF")));
        final int tagColor = isSelected ? Color.WHITE
                : ("BEST".equals(tagLabel) ? BADGE_GREEN : secondaryText);

        final TextView badge = new TextView(context);
        badge.setText(tagLabel);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setTextColor(tagColor);
        badge.setBackground(roundedDrawable(tagBg, dpToPx(5)));
        badge.setPadding((int) dpToPx(5), (int) dpToPx(2), (int) dpToPx(5), (int) dpToPx(2));
        topRow.addView(badge);

        card.addView(topRow);

        final long exactBytes = getWrappedAudioStreams().getSizeInBytes(idx);
        final String sizePart;
        if (exactBytes > 0) {
            sizePart = formatBytes(exactBytes) + " • ";
        } else {
            final long estBytes = estimateAudioBytes(as);
            sizePart = estBytes > 0 ? "~" + formatBytes(estBytes) + " • " : "";
        }
        final String coverPart = fmt == MediaFormat.M4A ? "Cover Art" : fmtLabel;

        final TextView subView = new TextView(context);
        subView.setText(sizePart + coverPart);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        subView.setTextColor(secondaryText);
        subView.setPadding(0, (int) dpToPx(4), 0, 0);
        card.addView(subView);

        card.setOnClickListener(v -> {
            selectedKind = 'a';
            selectedAudioIndex = idx;
            rebuildGrids();
        });

        return card;
    }

    private long getTotalVideoBytes(final int videoIdx) {
        if (videoIdx < 0 || videoIdx >= wrappedVideoStreams.getStreamsList().size()) {
            return 0;
        }
        long total = wrappedVideoStreams.getSizeInBytes(videoIdx);
        if (total <= 0) {
            return 0;
        }
        final SecondaryStreamHelper<AudioStream> sec = videoSecondaryStreams.get(videoIdx);
        if (sec != null && sec.getSizeInBytes() > 0) {
            total += sec.getSizeInBytes();
        }
        return total;
    }

    private long estimateVideoBytes(@NonNull final VideoStream vs, final int videoIdx) {
        final long dur = currentInfo != null ? currentInfo.getDuration() : 0;
        if (dur <= 0) {
            return 0;
        }
        long bps = vs.getBitrate();
        if (bps <= 0) {
            final int h = parseHeight(vs);
            if (h >= 2160) {
                bps = 12_000_000L;
            } else if (h >= 1440) {
                bps = 7_000_000L;
            } else if (h >= 1080) {
                bps = 3_200_000L;
            } else if (h >= 720) {
                bps = 1_600_000L;
            } else if (h >= 480) {
                bps = 850_000L;
            } else if (h >= 360) {
                bps = 500_000L;
            } else if (h >= 240) {
                bps = 280_000L;
            } else {
                bps = 140_000L;
            }
        } else if (bps < 20_000L) {
            bps *= 1000L;
        }
        long audioBps = 0;
        final SecondaryStreamHelper<AudioStream> sec = videoSecondaryStreams.get(videoIdx);
        if (sec != null && sec.getStream() != null) {
            final int ab = sec.getStream().getAverageBitrate();
            audioBps = (ab > 0 ? ab : 128) * 1000L;
        }
        return ((bps + audioBps) * dur) / 8L;
    }

    private long estimateAudioBytes(@NonNull final AudioStream as) {
        final long dur = currentInfo != null ? currentInfo.getDuration() : 0;
        if (dur <= 0) {
            return 0;
        }
        long kbps = as.getAverageBitrate();
        if (kbps <= 0) {
            kbps = 128;
        }
        return (kbps * 1000L * dur) / 8L;
    }

    private static String shortCodecTag(@Nullable final String rawCodec,
                                        @Nullable final MediaFormat fmt) {
        if (rawCodec != null && !rawCodec.trim().isEmpty()) {
            final String lower = rawCodec.toLowerCase(Locale.ROOT);
            if (lower.contains("av01") || lower.contains("av1")) {
                return "AV1";
            }
            if (lower.contains("vp9") || lower.contains("vp09")) {
                return "VP9";
            }
            if (lower.contains("avc") || lower.contains("h264")) {
                return "H.264";
            }
            if (lower.contains("hev") || lower.contains("hvc") || lower.contains("265")) {
                return "HEVC";
            }
        }
        if (fmt == MediaFormat.MPEG_4) {
            return "H.264";
        }
        if (fmt == MediaFormat.WEBM) {
            return "VP9";
        }
        return "Other";
    }

    private static String compactBadge(@Nullable final String rawCodec,
                                       @Nullable final MediaFormat fmt) {
        final String tag = shortCodecTag(rawCodec, fmt);
        return "H.264".equals(tag) ? "H264" : tag;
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

    private static String formatDuration(final long totalSeconds) {
        final long hours = totalSeconds / 3600;
        final long minutes = (totalSeconds % 3600) / 60;
        final long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    @Nullable
    private static String pickBestThumbnailUrl(@Nullable final List<Image> images) {
        if (images == null || images.isEmpty()) {
            return null;
        }
        String bestUrl = null;
        int bestScore = -1;
        for (final Image img : images) {
            if (img == null || img.getUrl() == null || img.getUrl().isEmpty()) {
                continue;
            }
            final int score = Math.max(img.getWidth(), img.getHeight());
            if (bestUrl == null || score >= bestScore) {
                bestScore = score;
                bestUrl = img.getUrl();
            }
        }
        return bestUrl;
    }

    private void loadThumbnailAsync(@NonNull final String thumbUrl) {
        final Thread loader = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(thumbUrl).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
                if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                    try (InputStream in = conn.getInputStream()) {
                        final Bitmap bmp = BitmapFactory.decodeStream(in);
                        if (bmp != null && isAdded()) {
                            requireActivity().runOnUiThread(() -> {
                                if (dialogBinding != null) {
                                    dialogBinding.snapThumbImage.setImageBitmap(bmp);
                                }
                            });
                        }
                    }
                }
            } catch (final Exception ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
        loader.setDaemon(true);
        loader.start();
    }

    private void saveThumbnailCover() {
        final String thumbUrl = pickBestThumbnailUrl(currentInfo.getThumbnails());
        if (thumbUrl == null) {
            return;
        }
        if (mainStorageVideo == null
                || mainStorageVideo.isDirect() == NewPipeSettings.useStorageAccessFramework(context)
                || mainStorageVideo.isInvalidSafStorage()) {
            Toast.makeText(context, getString(R.string.no_dir_yet), Toast.LENGTH_LONG).show();
            filenameTmp = getNameEditText() + ".jpg";
            mimeTmp = "image/jpeg";
            launchDirectoryPicker(requestDownloadPickVideoFolderLauncher);
            return;
        }
        Toast.makeText(context, "Saving HD cover...", Toast.LENGTH_SHORT).show();
        final String fileName = getNameEditText() + "_cover.jpg";
        final Context appCtx = context.getApplicationContext();
        final Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(thumbUrl).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
                final ByteArrayOutputStream raw = new ByteArrayOutputStream();
                final byte[] buf = new byte[8192];
                try (InputStream in = conn.getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        raw.write(buf, 0, n);
                    }
                }
                final Bitmap bmp = BitmapFactory.decodeByteArray(raw.toByteArray(), 0, raw.size());
                if (bmp == null) {
                    throw new IOException("Invalid image");
                }
                final ByteArrayOutputStream jpg = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, jpg);
                bmp.recycle();

                mainStorageVideo.mkdirs();
                final StoredFileHelper out = mainStorageVideo.createUniqueFile(fileName, "image/jpeg");
                if (out == null || !out.canWrite()) {
                    throw new IOException("Cannot write thumbnail");
                }
                try (SharpStream s = out.getStream()) {
                    s.write(jpg.toByteArray());
                    s.flush();
                }
                scanUri(appCtx, out.getUri());
                if (isAdded()) {
                    requireActivity().runOnUiThread(() -> Toast.makeText(appCtx,
                            "Cover saved: " + out.getName(), Toast.LENGTH_SHORT).show());
                }
            } catch (final Exception e) {
                if (isAdded()) {
                    requireActivity().runOnUiThread(() -> Toast.makeText(appCtx,
                            "Cover save failed", Toast.LENGTH_SHORT).show());
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private static void scanUri(@NonNull final Context ctx, @Nullable final Uri uri) {
        if (uri == null) {
            return;
        }
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            MediaScannerConnection.scanFile(ctx, new String[]{uri.getPath()}, null, null);
        } else if ("content".equalsIgnoreCase(uri.getScheme())
                && "com.android.externalstorage.documents".equals(uri.getAuthority())) {
            try {
                final String[] split = DocumentsContract.getDocumentId(uri).split(":", 2);
                if (split.length == 2 && "primary".equalsIgnoreCase(split[0])) {
                    final String path = Environment.getExternalStorageDirectory() + "/" + split[1];
                    MediaScannerConnection.scanFile(ctx, new String[]{path}, null, null);
                }
            } catch (final Exception ignored) {
            }
        }
    }

    private void showSubtitlePickerDialog() {
        final List<SubtitlesStream> subs = wrappedSubtitleStreams.getStreamsList();
        if (subs.isEmpty()) {
            Toast.makeText(context, "No subtitles available", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[subs.size()];
        for (int i = 0; i < subs.size(); i++) {
            final SubtitlesStream s = subs.get(i);
            final String fmt = s.getFormat() != null ? s.getFormat().getName() : "SUB";
            labels[i] = s.getDisplayLanguageName() + " (" + s.getLanguageTag() + ") • " + fmt;
        }
        new AlertDialog.Builder(context)
                .setTitle("Download Subtitles")
                .setItems(labels, (d, which) -> {
                    selectedSubtitleIndex = which;
                    selectedKind = 's';
                    prepareSelectedDownload();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private GradientDrawable roundedDrawable(final int color, final float radiusPx) {
        final GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private float dpToPx(final float dp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                requireContext().getResources().getDisplayMetrics());
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        disposables.clear();
    }

    @Override
    public void onDestroyView() {
        dialogBinding = null;
        super.onDestroyView();
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle outState) {
        super.onSaveInstanceState(outState);
        Bridge.saveInstanceState(this, outState);
    }

    private void fetchStreamsSize() {
        disposables.clear();
        disposables.add(StreamInfoWrapper.fetchMoreInfoForWrapper(wrappedVideoStreams)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> rebuildGrids(),
                        throwable -> {
                        }));
        disposables.add(StreamInfoWrapper.fetchMoreInfoForWrapper(getWrappedAudioStreams())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> rebuildGrids(),
                        throwable -> {
                        }));
    }

    @Override
    public void onItemSelected(final AdapterView<?> parent,
                               final View view,
                               final int position,
                               final long id) {
        if (parent.getId() == R.id.audio_track_spinner) {
            final boolean trackChanged = selectedAudioTrackIndex != position;
            selectedAudioTrackIndex = position;
            if (trackChanged) {
                updateSecondaryStreams();
                rebuildGrids();
                fetchStreamsSize();
            }
        }
    }

    @Override
    public void onNothingSelected(final AdapterView<?> parent) {
    }

    private StreamInfoWrapper<AudioStream> getWrappedAudioStreams() {
        if (selectedAudioTrackIndex < 0 || selectedAudioTrackIndex >= wrappedAudioTracks.size()) {
            return StreamInfoWrapper.empty();
        }
        return wrappedAudioTracks.getTracksList().get(selectedAudioTrackIndex);
    }

    private int getSubtitleIndexBy(@NonNull final List<SubtitlesStream> streams) {
        final Localization preferredLocalization = NewPipe.getPreferredLocalization();
        int candidate = 0;
        for (int i = 0; i < streams.size(); i++) {
            final Locale streamLocale = streams.get(i).getLocale();
            final boolean languageEquals = streamLocale.getLanguage() != null
                    && preferredLocalization.getLanguageCode() != null
                    && streamLocale.getLanguage()
                    .equals(new Locale(preferredLocalization.getLanguageCode()).getLanguage());
            final boolean countryEquals = streamLocale.getCountry() != null
                    && streamLocale.getCountry().equals(preferredLocalization.getCountryCode());
            if (languageEquals) {
                if (countryEquals) {
                    return i;
                }
                candidate = i;
            }
        }
        return candidate;
    }

    @NonNull
    private String getNameEditText() {
        final String str = Objects.requireNonNull(dialogBinding.fileName.getText()).toString()
                .trim();
        return FilenameUtils.createFilename(context, str.isEmpty() ? currentInfo.getName() : str);
    }

    private void showFailedDialog(@StringRes final int msg) {
        new AlertDialog.Builder(context)
                .setTitle(R.string.general_error)
                .setMessage(msg)
                .setNegativeButton(getString(R.string.ok), null)
                .show();
    }

    private void launchDirectoryPicker(final ActivityResultLauncher<Intent> launcher) {
        NoFileManagerSafeGuard.launchSafe(launcher, StoredDirectoryHelper.getPicker(context), TAG,
                context);
    }

    private void requestDownloadPickAudioFolderResult(final ActivityResult result) {
        requestDownloadPickFolderResult(
                result, getString(R.string.download_path_audio_key), DownloadManager.TAG_AUDIO);
    }

    private void requestDownloadPickVideoFolderResult(final ActivityResult result) {
        requestDownloadPickFolderResult(
                result, getString(R.string.download_path_video_key), DownloadManager.TAG_VIDEO);
    }

    private void requestDownloadSaveAsResult(@NonNull final ActivityResult result) {
        if (result.getResultCode() != Activity.RESULT_OK) {
            return;
        }
        if (result.getData() == null || result.getData().getData() == null) {
            showFailedDialog(R.string.general_error);
            return;
        }
        if (FilePickerActivityHelper.isOwnFileUri(context, result.getData().getData())) {
            final File file = Utils.getFileForUri(result.getData().getData());
            checkSelectedDownload(null, Uri.fromFile(file), file.getName(),
                    StoredFileHelper.DEFAULT_MIME);
            return;
        }
        final DocumentFile docFile = DocumentFile.fromSingleUri(context,
                result.getData().getData());
        if (docFile == null) {
            showFailedDialog(R.string.general_error);
            return;
        }
        checkSelectedDownload(null, result.getData().getData(), docFile.getName(),
                docFile.getType());
    }

    private void requestDownloadPickFolderResult(@NonNull final ActivityResult result,
                                                 final String key,
                                                 final String tag) {
        if (result.getResultCode() != Activity.RESULT_OK) {
            return;
        }
        if (result.getData() == null || result.getData().getData() == null) {
            showFailedDialog(R.string.general_error);
            return;
        }
        Uri uri = result.getData().getData();
        if (FilePickerActivityHelper.isOwnFileUri(context, uri)) {
            uri = Uri.fromFile(Utils.getFileForUri(uri));
        } else {
            context.grantUriPermission(context.getPackageName(), uri,
                    StoredDirectoryHelper.PERMISSION_FLAGS);
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(key,
                uri.toString()).apply();
        try {
            final StoredDirectoryHelper mainStorage = new StoredDirectoryHelper(context, uri, tag);
            if ("image/jpeg".equals(mimeTmp)) {
                mainStorageVideo = mainStorage;
                saveThumbnailCover();
            } else {
                checkSelectedDownload(mainStorage, mainStorage.findFile(filenameTmp),
                        filenameTmp, mimeTmp);
            }
        } catch (final IOException e) {
            showFailedDialog(R.string.general_error);
        }
    }

    private void prepareSelectedDownload() {
        final StoredDirectoryHelper mainStorage;
        final MediaFormat format;
        final String selectedMediaType;
        final long size;

        filenameTmp = getNameEditText().concat(".");

        if (selectedKind == 'a') {
            selectedMediaType = getString(R.string.last_download_type_audio_key);
            mainStorage = mainStorageAudio;
            final AudioStream as = getWrappedAudioStreams().getStreamsList().get(selectedAudioIndex);
            format = as.getFormat();
            size = getWrappedAudioStreams().getSizeInBytes(selectedAudioIndex);
            if (format == MediaFormat.WEBMA_OPUS) {
                mimeTmp = "audio/ogg";
                filenameTmp += "opus";
            } else if (format != null) {
                mimeTmp = format.mimeType;
                filenameTmp += format.getSuffix();
            }
        } else if (selectedKind == 'v') {
            selectedMediaType = getString(R.string.last_download_type_video_key);
            mainStorage = mainStorageVideo;
            final VideoStream vs = wrappedVideoStreams.getStreamsList().get(selectedVideoIndex);
            format = vs.getFormat();
            size = getTotalVideoBytes(selectedVideoIndex);
            if (format != null) {
                mimeTmp = format.mimeType;
                filenameTmp += format.getSuffix();
            }
        } else if (selectedKind == 's') {
            selectedMediaType = getString(R.string.last_download_type_subtitle_key);
            mainStorage = mainStorageVideo;
            final SubtitlesStream ss = wrappedSubtitleStreams.getStreamsList()
                    .get(selectedSubtitleIndex);
            format = ss.getFormat();
            size = wrappedSubtitleStreams.getSizeInBytes(selectedSubtitleIndex);
            if (format != null) {
                mimeTmp = format.mimeType;
            }
            if (format == MediaFormat.TTML) {
                filenameTmp = getNameEditText() + "." + ss.getLanguageTag()
                        + "." + MediaFormat.SRT.getSuffix();
            } else if (format != null) {
                filenameTmp = getNameEditText() + "." + ss.getLanguageTag()
                        + "." + format.getSuffix();
            }
        } else {
            return;
        }

        if (!askForSavePath && (mainStorage == null
                || mainStorage.isDirect() == NewPipeSettings.useStorageAccessFramework(context)
                || mainStorage.isInvalidSafStorage())) {
            Toast.makeText(context, getString(R.string.no_dir_yet),
                    Toast.LENGTH_LONG).show();
            if (selectedKind == 'a') {
                launchDirectoryPicker(requestDownloadPickAudioFolderLauncher);
            } else {
                launchDirectoryPicker(requestDownloadPickVideoFolderLauncher);
            }
            return;
        }

        if (askForSavePath) {
            final Uri initialPath;
            if (NewPipeSettings.useStorageAccessFramework(context)) {
                initialPath = null;
            } else {
                final File initialSavePath = selectedKind == 'a'
                        ? NewPipeSettings.getDir(Environment.DIRECTORY_MUSIC)
                        : NewPipeSettings.getDir(Environment.DIRECTORY_MOVIES);
                initialPath = Uri.parse(initialSavePath.getAbsolutePath());
            }
            NoFileManagerSafeGuard.launchSafe(requestDownloadSaveAsLauncher,
                    StoredFileHelper.getNewPicker(context, filenameTmp, mimeTmp, initialPath), TAG,
                    context);
            return;
        }

        final long freeSpace = mainStorage.getFreeStorageSpace();
        if (freeSpace <= size) {
            Toast.makeText(context, getString(R.string.error_insufficient_storage),
                    Toast.LENGTH_LONG).show();
            final Intent storageSettingsIntent = new Intent(Settings.
                    ACTION_INTERNAL_STORAGE_SETTINGS);
            if (storageSettingsIntent.resolveActivity(context.getPackageManager()) != null) {
                startActivity(storageSettingsIntent);
            }
            return;
        }

        checkSelectedDownload(mainStorage, mainStorage.findFile(filenameTmp), filenameTmp, mimeTmp);
        prefs.edit().putString(getString(R.string.last_used_download_type), selectedMediaType)
                .apply();
    }

    private void checkSelectedDownload(final StoredDirectoryHelper mainStorage,
                                       final Uri targetFile,
                                       final String filename,
                                       final String mime) {
        StoredFileHelper storage;
        try {
            if (mainStorage == null) {
                storage = new StoredFileHelper(context, null, targetFile, "");
            } else if (targetFile == null) {
                storage = new StoredFileHelper(mainStorage.getUri(), filename, mime,
                        mainStorage.getTag());
            } else {
                storage = new StoredFileHelper(context, mainStorage.getUri(), targetFile,
                        mainStorage.getTag());
            }
        } catch (final Exception e) {
            ErrorUtil.createNotification(requireContext(),
                    new ErrorInfo(e, UserAction.DOWNLOAD_FAILED, "Getting storage"));
            return;
        }

        final MissionState state = downloadManager.checkForExistingMission(storage);
        @StringRes final int msgBtn;
        @StringRes final int msgBody;

        switch (state) {
            case Finished:
                msgBtn = R.string.overwrite;
                msgBody = R.string.overwrite_finished_warning;
                break;
            case Pending:
                msgBtn = R.string.overwrite;
                msgBody = R.string.download_already_pending;
                break;
            case PendingRunning:
                msgBtn = R.string.generate_unique_name;
                msgBody = R.string.download_already_running;
                break;
            case None:
                if (mainStorage == null) {
                    if (!storage.existsAsFile() && !storage.create()) {
                        showFailedDialog(R.string.error_file_creation);
                        return;
                    }
                    continueSelectedDownload(storage);
                    return;
                } else if (targetFile == null) {
                    if (!mainStorage.mkdirs()) {
                        showFailedDialog(R.string.error_path_creation);
                        return;
                    }
                    storage = mainStorage.createFile(filename, mime);
                    if (storage == null || !storage.canWrite()) {
                        showFailedDialog(R.string.error_file_creation);
                        return;
                    }
                    continueSelectedDownload(storage);
                    return;
                }
                msgBtn = R.string.overwrite;
                msgBody = R.string.overwrite_unrelated_warning;
                break;
            default:
                return;
        }

        final AlertDialog.Builder askDialog = new AlertDialog.Builder(context)
                .setTitle(R.string.download_dialog_title)
                .setMessage(msgBody)
                .setNegativeButton(R.string.cancel, null);
        final StoredFileHelper finalStorage = storage;

        if (mainStorage == null) {
            if (state == MissionState.Pending || state == MissionState.Finished) {
                askDialog.setPositiveButton(msgBtn, (dialog, which) -> {
                    dialog.dismiss();
                    downloadManager.forgetMission(finalStorage);
                    continueSelectedDownload(finalStorage);
                });
            }
            askDialog.show();
            return;
        }

        askDialog.setPositiveButton(msgBtn, (dialog, which) -> {
            dialog.dismiss();
            StoredFileHelper storageNew;
            switch (state) {
                case Finished:
                case Pending:
                    downloadManager.forgetMission(finalStorage);
                case None:
                    if (targetFile == null) {
                        storageNew = mainStorage.createFile(filename, mime);
                    } else {
                        try {
                            storageNew = new StoredFileHelper(context, mainStorage.getUri(),
                                    targetFile, mainStorage.getTag());
                        } catch (final IOException e) {
                            storageNew = null;
                        }
                    }
                    if (storageNew != null && storageNew.canWrite()) {
                        continueSelectedDownload(storageNew);
                    } else {
                        showFailedDialog(R.string.error_file_creation);
                    }
                    break;
                case PendingRunning:
                    storageNew = mainStorage.createUniqueFile(filename, mime);
                    if (storageNew == null) {
                        showFailedDialog(R.string.error_file_creation);
                    } else {
                        continueSelectedDownload(storageNew);
                    }
                    break;
            }
        });
        askDialog.show();
    }

    private void continueSelectedDownload(@NonNull final StoredFileHelper storage) {
        if (!storage.canWrite()) {
            showFailedDialog(R.string.permission_denied);
            return;
        }

        try {
            if (storage.length() > 0) {
                storage.truncate();
            }
        } catch (final IOException e) {
            showFailedDialog(R.string.overwrite_failed);
            return;
        }

        final Stream selectedStream;
        Stream secondaryStream = null;
        final char kind;
        int threads = dialogBinding.threads.getProgress() + 1;
        final String[] urls;
        final List<MissionRecoveryInfo> recoveryInfo;
        String psName = null;
        String[] psArgs = null;
        long nearLength = 0;

        if (selectedKind == 'a') {
            kind = 'a';
            selectedStream = getWrappedAudioStreams().getStreamsList().get(selectedAudioIndex);
            if (selectedStream.getFormat() == MediaFormat.M4A) {
                psName = Postprocessing.ALGORITHM_M4A_NO_DASH;
            } else if (selectedStream.getFormat() == MediaFormat.WEBMA_OPUS) {
                psName = Postprocessing.ALGORITHM_OGG_FROM_WEBM_DEMUXER;
            }
        } else if (selectedKind == 'v') {
            kind = 'v';
            selectedStream = wrappedVideoStreams.getStreamsList().get(selectedVideoIndex);
            final SecondaryStreamHelper<AudioStream> secondary =
                    videoSecondaryStreams.get(selectedVideoIndex);

            if (secondary != null) {
                secondaryStream = secondary.getStream();
                if (selectedStream.getFormat() == MediaFormat.MPEG_4) {
                    psName = Postprocessing.ALGORITHM_MP4_FROM_DASH_MUXER;
                } else {
                    psName = Postprocessing.ALGORITHM_WEBM_MUXER;
                }
                final long videoSize = wrappedVideoStreams.getSizeInBytes(
                        (VideoStream) selectedStream);
                if (secondary.getSizeInBytes() > 0 && videoSize > 0) {
                    nearLength = secondary.getSizeInBytes() + videoSize;
                }
            }
        } else if (selectedKind == 's') {
            threads = 1;
            kind = 's';
            selectedStream = wrappedSubtitleStreams.getStreamsList().get(selectedSubtitleIndex);
            if (selectedStream.getFormat() == MediaFormat.TTML) {
                psName = Postprocessing.ALGORITHM_TTML_CONVERTER;
                psArgs = new String[]{
                        selectedStream.getFormat().getSuffix(),
                        "false"
                };
            }
        } else {
            return;
        }

        if (secondaryStream == null) {
            urls = new String[]{selectedStream.getContent()};
            recoveryInfo = List.of(new MissionRecoveryInfo(selectedStream));
        } else {
            if (secondaryStream.getDeliveryMethod() != PROGRESSIVE_HTTP) {
                throw new IllegalArgumentException("Unsupported stream delivery format"
                        + secondaryStream.getDeliveryMethod());
            }
            urls = new String[]{selectedStream.getContent(), secondaryStream.getContent()};
            recoveryInfo = List.of(
                    new MissionRecoveryInfo(selectedStream),
                    new MissionRecoveryInfo(secondaryStream)
            );
        }

        DownloadManagerService.startMission(context, urls, storage, kind, threads,
                currentInfo, psName, psArgs, nearLength, new ArrayList<>(recoveryInfo));

        Toast.makeText(context, getString(R.string.download_has_started),
                Toast.LENGTH_SHORT).show();

        dismiss();
    }
}
