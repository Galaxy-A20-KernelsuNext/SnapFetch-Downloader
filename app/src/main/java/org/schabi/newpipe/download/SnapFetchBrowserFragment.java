package org.schabi.newpipe.download;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.nononsenseapps.filepicker.Utils;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.RouterActivity;
import org.schabi.newpipe.databinding.SnapfetchBrowserFragmentBinding;
import org.schabi.newpipe.fragments.BackPressable;
import org.schabi.newpipe.settings.NewPipeSettings;
import org.schabi.newpipe.streams.io.NoFileManagerSafeGuard;
import org.schabi.newpipe.streams.io.StoredDirectoryHelper;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.FilePickerActivityHelper;
import org.schabi.newpipe.util.FilenameUtils;
import org.schabi.newpipe.util.ThemeHelper;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.service.DownloadManagerService;
import us.shandian.giga.service.DownloadManagerService.DownloadManagerBinder;

public class SnapFetchBrowserFragment extends Fragment implements BackPressable {
    private static final String ARG_URL = "arg_url";
    private static final String DEFAULT_HOME = "https://www.google.com";
    private static final long MIN_VALID_MEDIA_BYTES = 600_000L; // skip tiny previews/ads (< 600 KB)

    private static final Pattern QUALITY_PATTERN =
            Pattern.compile("(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240|144)[pP]?(?:[^0-9]|$)");

    private static final String JS_SNIFFER =
            "(function(){try{"
            + "if(window.__snapSnifferInstalled)return;window.__snapSnifferInstalled=true;"
            + "var report=function(u,m,q){"
            + "if(!u||typeof u!=='string'||u.indexOf('blob:')===0)return;"
            + "u=u.replace(/\\\\\\//g,'/');"
            + "if(u.indexOf('http')===0){SnapBridge.onMediaFound(u,document.title||'',m||'video/mp4',q||'');}"
            + "};"
            + "var scanScripts=function(){"
            + "try{"
            + "var html=document.documentElement?document.documentElement.innerHTML:'';"
            + "var re=/https?:\\\\?\\/\\\\?\\/[^\"'\\s<>]+?\\.mp4[^\"'\\s<>]*/gi;"
            + "var m,cnt=0;"
            + "while((m=re.exec(html))!==null&&cnt<20){cnt++;report(m[0],'video/mp4','');}"
            + "}catch(e){}"
            + "};"
            + "var scan=function(){"
            + "document.querySelectorAll('video,audio,source').forEach(function(el){"
            + "report(el.currentSrc||el.src,el.type||'','');"
            + "});"
            + "var og=document.querySelector('meta[property=\"og:video\"],meta[property=\"og:video:url\"]');"
            + "if(og)report(og.getAttribute('content'),'video/mp4','');"
            + "scanScripts();"
            + "};"
            + "var origPlay=HTMLMediaElement.prototype.play;"
            + "HTMLMediaElement.prototype.play=function(){"
            + "try{report(this.currentSrc||this.src,'video/mp4','');scanScripts();}catch(e){}"
            + "return origPlay.apply(this,arguments);"
            + "};"
            + "setInterval(scan,2500);scan();"
            + "}catch(e){}})();";

    private SnapfetchBrowserFragmentBinding binding;
    private final Map<String, DetectedMedia> detectedByKey = new LinkedHashMap<>();
    private final ExecutorService probeExecutor = Executors.newFixedThreadPool(3);
    private String currentPageTitle = "Video";
    private String currentPageUrl = DEFAULT_HOME;

    private StoredDirectoryHelper mainStorageVideo;
    private StoredDirectoryHelper mainStorageAudio;
    private DownloadManager downloadManager;
    private DetectedMedia pendingDownloadMedia;

    private final ActivityResultLauncher<Intent> pickVideoFolderLauncher =
            registerForActivityResult(new StartActivityForResult(), this::onPickVideoFolderResult);
    private final ActivityResultLauncher<Intent> pickAudioFolderLauncher =
            registerForActivityResult(new StartActivityForResult(), this::onPickAudioFolderResult);

    public static SnapFetchBrowserFragment newInstance(@Nullable final String url) {
        final SnapFetchBrowserFragment f = new SnapFetchBrowserFragment();
        if (!TextUtils.isEmpty(url)) {
            final Bundle b = new Bundle();
            b.putString(ARG_URL, url);
            f.setArguments(b);
        }
        return f;
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        binding = SnapfetchBrowserFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull final View view,
                              @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        bindDownloadService();
        applyThemeStyling();
        setupQuickSiteChips();
        setupWebView();
        setupControls();

        String initialUrl = getArguments() != null ? getArguments().getString(ARG_URL) : null;
        if (TextUtils.isEmpty(initialUrl)) {
            initialUrl = DEFAULT_HOME;
        }
        loadUrlInput(initialUrl);
    }

    private void bindDownloadService() {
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
                ctx.unbindService(this);
            }

            @Override
            public void onServiceDisconnected(final ComponentName name) {
            }
        }, Context.BIND_AUTO_CREATE);
    }

    private int getAccentColor() {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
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

    private void applyThemeStyling() {
        final Context ctx = requireContext();
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final int barBase = isLight ? Color.WHITE : Color.parseColor("#0D1117");
        final int barBg = blendColors(barBase, accent, 0.03f);
        final int inputBg = blendColors(ContextCompat.getColor(ctx,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color), accent, 0.05f);
        final int textPrimary = isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6");
        final int hintColor = isLight ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF");

        binding.snapBrowserRoot.setBackgroundColor(barBg);
        binding.snapBrowserTopbar.setBackgroundColor(barBg);
        binding.snapBrowserBack.setTextColor(textPrimary);
        binding.snapBrowserForward.setTextColor(textPrimary);
        binding.snapBrowserGo.setTextColor(textPrimary);
        binding.snapBrowserUrl.setTextColor(textPrimary);
        binding.snapBrowserUrl.setHintTextColor(hintColor);
        binding.snapBrowserUrl.setBackground(roundedDrawable(inputBg, dpToPx(12)));
        binding.snapBrowserDownloadFab.setBackground(roundedDrawable(accent, dpToPx(24)));
    }

    private void setupQuickSiteChips() {
        final String[][] sites = {
                {"YouTube", "https://m.youtube.com"},
                {"Facebook", "https://m.facebook.com"},
                {"Instagram", "https://www.instagram.com"},
                {"TikTok", "https://www.tiktok.com"},
                {"X / Twitter", "https://x.com"},
                {"Vimeo", "https://vimeo.com"},
                {"Dailymotion", "https://www.dailymotion.com"}
        };

        final Context ctx = requireContext();
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final int chipBg = isLight
                ? Color.argb(20, Color.red(accent), Color.green(accent), Color.blue(accent))
                : Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent));
        final int chipText = isLight ? Color.parseColor("#1F2937") : Color.parseColor("#E5E7EB");

        binding.snapBrowserChips.removeAllViews();
        for (final String[] s : sites) {
            final TextView chip = new TextView(ctx);
            chip.setText(s[0]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setTypeface(null, Typeface.BOLD);
            chip.setTextColor(chipText);
            chip.setBackground(roundedDrawable(chipBg, dpToPx(16)));
            chip.setPadding((int) dpToPx(12), (int) dpToPx(6), (int) dpToPx(12), (int) dpToPx(6));

            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd((int) dpToPx(8));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> loadUrlInput(s[1]));
            binding.snapBrowserChips.addView(chip);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void setupWebView() {
        final WebView web = binding.snapBrowserWebview;
        final WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setAllowFileAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new SnapBridge(), "SnapBridge");

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(final WebView view, final int newProgress) {
                if (binding == null) {
                    return;
                }
                binding.snapBrowserProgress.setProgress(newProgress);
                binding.snapBrowserProgress.setVisibility(
                        newProgress < 100 ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onReceivedTitle(final WebView view, final String title) {
                if (!TextUtils.isEmpty(title)) {
                    currentPageTitle = title;
                }
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(final WebView view,
                                                    final WebResourceRequest request) {
                final String url = request.getUrl().toString();
                return !url.startsWith("http://") && !url.startsWith("https://");
            }

            @Override
            public void onPageStarted(final WebView view,
                                      final String url,
                                      final android.graphics.Bitmap favicon) {
                currentPageUrl = url;
                if (binding != null) {
                    binding.snapBrowserUrl.setText(url);
                }
                synchronized (detectedByKey) {
                    detectedByKey.clear();
                }
                updateDownloadFab();
            }

            @Override
            public void onPageFinished(final WebView view, final String url) {
                currentPageUrl = url;
                if (binding != null) {
                    binding.snapBrowserUrl.setText(url);
                    view.evaluateJavascript(JS_SNIFFER, null);
                    updateDownloadFab();
                }
            }

            @Nullable
            @Override
            public WebResourceResponse shouldInterceptRequest(final WebView view,
                                                              final WebResourceRequest request) {
                final String url = request.getUrl().toString();
                if (isLikelyMediaUrl(url)) {
                    recordMedia(url, currentPageTitle, guessMime(url), "");
                }
                return super.shouldInterceptRequest(view, request);
            }
        });
    }

    private void setupControls() {
        binding.snapBrowserBack.setOnClickListener(v -> {
            if (binding.snapBrowserWebview.canGoBack()) {
                binding.snapBrowserWebview.goBack();
            }
        });
        binding.snapBrowserForward.setOnClickListener(v -> {
            if (binding.snapBrowserWebview.canGoForward()) {
                binding.snapBrowserWebview.goForward();
            }
        });
        binding.snapBrowserGo.setOnClickListener(v -> binding.snapBrowserWebview.reload());

        binding.snapBrowserUrl.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                loadUrlInput(binding.snapBrowserUrl.getText().toString());
                hideKeyboard();
                return true;
            }
            return false;
        });

        binding.snapBrowserDownloadFab.setOnClickListener(v -> showDetectedMediaDialog());
    }

    public void loadUrlInput(@Nullable final String rawInput) {
        if (binding == null || TextUtils.isEmpty(rawInput)) {
            return;
        }
        String input = rawInput.trim();
        if (!input.startsWith("http://") && !input.startsWith("https://")) {
            if (input.contains(".") && !input.contains(" ")) {
                input = "https://" + input;
            } else {
                input = "https://www.google.com/search?q="
                        + URLEncoder.encode(input, StandardCharsets.UTF_8);
            }
        }
        binding.snapBrowserUrl.setText(input);
        binding.snapBrowserWebview.loadUrl(input);
    }

    private void hideKeyboard() {
        final InputMethodManager imm = (InputMethodManager) requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && binding != null) {
            imm.hideSoftInputFromWindow(binding.snapBrowserUrl.getWindowToken(), 0);
        }
    }

    private static boolean isYouTubeVideoUrl(@Nullable final String url) {
        if (url == null) {
            return false;
        }
        final String lower = url.toLowerCase(Locale.ROOT);
        return (lower.contains("youtube.com/watch")
                || lower.contains("youtube.com/shorts/")
                || lower.contains("youtu.be/"));
    }

    private static boolean isLikelyMediaUrl(@Nullable final String url) {
        if (url == null || !url.startsWith("http")) {
            return false;
        }
        final String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("googlevideo.com")
                || lower.contains(".m3u8")
                || lower.contains(".m4s")
                || lower.contains(".ts?")
                || lower.endsWith(".ts")
                || lower.contains("preview")
                || lower.contains("thumb")
                || lower.contains("sprite")
                || lower.contains("teaser")
                || lower.contains(".jpg")
                || lower.contains(".jpeg")
                || lower.contains(".png")
                || lower.contains(".webp")
                || lower.contains(".css")
                || lower.contains(".js")) {
            return false;
        }
        return lower.contains(".mp4")
                || lower.contains(".m4a")
                || lower.contains(".mp3")
                || lower.contains(".webm")
                || lower.contains("mime=video%2fmp4")
                || lower.contains("mime=video/mp4")
                || lower.contains("mime=audio/mp4");
    }

    private static String guessMime(@NonNull final String url) {
        final String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains(".mp3")) {
            return "audio/mpeg";
        }
        if (lower.contains(".m4a")) {
            return "audio/mp4";
        }
        if (lower.contains(".webm")) {
            return "video/webm";
        }
        return "video/mp4";
    }

    private static String buildDedupKey(@NonNull final String url) {
        try {
            final URI uri = new URI(url);
            final String path = uri.getPath() != null ? uri.getPath() : url;
            final int q = extractResolutionScore(url);
            return uri.getHost() + "|" + path + "|" + q;
        } catch (final Exception e) {
            return url;
        }
    }

    private static int extractResolutionScore(@NonNull final String text) {
        final Matcher m = QUALITY_PATTERN.matcher(text);
        int best = 0;
        while (m.find()) {
            try {
                final int val = Integer.parseInt(m.group(1));
                if (val > best) {
                    best = val;
                }
            } catch (final Exception ignored) {
            }
        }
        return best;
    }

    private void recordMedia(@NonNull final String url,
                             @Nullable final String title,
                             @Nullable final String mime,
                             @Nullable final String qualityHint) {
        if (!isLikelyMediaUrl(url)) {
            return;
        }
        final String key = buildDedupKey(url);
        final DetectedMedia item;
        synchronized (detectedByKey) {
            if (detectedByKey.size() >= 15 || detectedByKey.containsKey(key)) {
                return;
            }
            final String cleanTitle = !TextUtils.isEmpty(title) ? title : currentPageTitle;
            final String cleanMime = !TextUtils.isEmpty(mime) ? mime : guessMime(url);
            int res = extractResolutionScore(url);
            if (res == 0 && !TextUtils.isEmpty(qualityHint)) {
                res = extractResolutionScore(qualityHint);
            }
            item = new DetectedMedia(key, url, cleanTitle, cleanMime, res);
            detectedByKey.put(key, item);
        }
        probeMediaSizeAsync(item);
        if (isAdded()) {
            requireActivity().runOnUiThread(this::updateDownloadFab);
        }
    }

    private void probeMediaSizeAsync(@NonNull final DetectedMedia item) {
        final String pageUrl = currentPageUrl;
        probeExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(item.url).openConnection();
                conn.setRequestMethod("HEAD");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
                if (!TextUtils.isEmpty(pageUrl)) {
                    conn.setRequestProperty("Referer", pageUrl);
                    final String cookies = CookieManager.getInstance().getCookie(pageUrl);
                    if (!TextUtils.isEmpty(cookies)) {
                        conn.setRequestProperty("Cookie", cookies);
                    }
                }
                final int code = conn.getResponseCode();
                if (code >= 200 && code < 400) {
                    final long len = conn.getContentLengthLong();
                    if (len > 0 && len < MIN_VALID_MEDIA_BYTES) {
                        synchronized (detectedByKey) {
                            detectedByKey.remove(item.key);
                        }
                    } else if (len > 0) {
                        item.sizeBytes = len;
                    }
                }
            } catch (final Exception ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
            if (isAdded()) {
                requireActivity().runOnUiThread(this::updateDownloadFab);
            }
        });
    }

    private void updateDownloadFab() {
        if (binding == null) {
            return;
        }
        final boolean isYt = isYouTubeVideoUrl(currentPageUrl);
        final int count;
        synchronized (detectedByKey) {
            count = detectedByKey.size();
        }
        if (isYt) {
            binding.snapBrowserDownloadFab.setText("⚡  Fetch Formats");
            binding.snapBrowserDownloadFab.setVisibility(View.VISIBLE);
        } else if (count > 0) {
            binding.snapBrowserDownloadFab.setText("⬇  Download (" + count + ")");
            binding.snapBrowserDownloadFab.setVisibility(View.VISIBLE);
        } else {
            binding.snapBrowserDownloadFab.setVisibility(View.GONE);
        }
    }

    private void showDetectedMediaDialog() {
        if (isYouTubeVideoUrl(currentPageUrl)) {
            final Intent i = new Intent(requireContext(), RouterActivity.class);
            i.setAction(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, currentPageUrl);
            startActivity(i);
            return;
        }

        final List<DetectedMedia> list;
        synchronized (detectedByKey) {
            list = new ArrayList<>(detectedByKey.values());
        }
        if (list.isEmpty()) {
            Toast.makeText(requireContext(),
                    "Play the video first so SnapFetch can detect its formats",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        list.sort((a, b) -> {
            final int qCmp = Integer.compare(b.resolution, a.resolution);
            if (qCmp != 0) {
                return qCmp;
            }
            return Long.compare(b.sizeBytes, a.sizeBytes);
        });

        final String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            final DetectedMedia m = list.get(i);
            final String typeTag = m.mime.startsWith("audio/") ? "AUDIO"
                    : (m.resolution > 0 ? m.resolution + "p" : "MP4");
            final String fmt = m.mime.contains("webm") ? "WEBM"
                    : (m.mime.contains("mpeg") ? "MP3"
                    : (m.mime.startsWith("audio/") ? "M4A" : "MP4"));
            final String sizePart = m.sizeBytes > 0 ? " • " + formatBytes(m.sizeBytes) : "";
            final String shortTitle = m.title.length() > 38
                    ? m.title.substring(0, 38) + "..." : m.title;
            labels[i] = typeTag + " • " + fmt + sizePart + "\n" + shortTitle;
        }

        new AlertDialog.Builder(requireContext())
                .setTitle("Select Quality (" + list.size() + ")")
                .setItems(labels, (d, which) -> startBrowserDownload(list.get(which)))
                .setNegativeButton(R.string.cancel, null)
                .show();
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

    private void startBrowserDownload(@NonNull final DetectedMedia media) {
        final Context ctx = requireContext();
        final boolean isAudio = media.mime.startsWith("audio/");
        final char kind = isAudio ? 'a' : 'v';
        final StoredDirectoryHelper storageDir = isAudio ? mainStorageAudio : mainStorageVideo;

        if (storageDir == null
                || storageDir.isDirect() == NewPipeSettings.useStorageAccessFramework(ctx)
                || storageDir.isInvalidSafStorage()) {
            pendingDownloadMedia = media;
            Toast.makeText(ctx, getString(R.string.no_dir_yet), Toast.LENGTH_LONG).show();
            NoFileManagerSafeGuard.launchSafe(
                    isAudio ? pickAudioFolderLauncher : pickVideoFolderLauncher,
                    StoredDirectoryHelper.getPicker(ctx), "SnapBrowser", ctx);
            return;
        }

        final String ext = media.mime.contains("mpeg") ? "mp3"
                : (media.mime.contains("mp4") && isAudio ? "m4a"
                : (media.mime.contains("webm") ? "webm" : "mp4"));
        final String resTag = media.resolution > 0 ? "_" + media.resolution + "p" : "";
        final String safeName = FilenameUtils.createFilename(ctx, media.title) + resTag + "." + ext;

        if (!storageDir.mkdirs()) {
            Toast.makeText(ctx, R.string.error_path_creation, Toast.LENGTH_SHORT).show();
            return;
        }
        final StoredFileHelper out = storageDir.createUniqueFile(safeName, media.mime);
        if (out == null || !out.canWrite()) {
            Toast.makeText(ctx, R.string.error_file_creation, Toast.LENGTH_SHORT).show();
            return;
        }

        final int threads = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(getString(R.string.default_download_threads), 6);

        DownloadManagerService.startMission(ctx, new String[]{media.url}, out, kind, threads,
                null, null, null, media.sizeBytes, new ArrayList<>());
        Toast.makeText(ctx, getString(R.string.download_has_started), Toast.LENGTH_SHORT).show();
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
            if (pendingDownloadMedia != null) {
                final DetectedMedia m = pendingDownloadMedia;
                pendingDownloadMedia = null;
                startBrowserDownload(m);
            }
        } catch (final IOException ignored) {
        }
    }

    @Override
    public boolean onBackPressed() {
        if (binding != null && binding.snapBrowserWebview.canGoBack()) {
            binding.snapBrowserWebview.goBack();
            return true;
        }
        return false;
    }

    @Override
    public void onDestroyView() {
        probeExecutor.shutdownNow();
        if (binding != null) {
            binding.snapBrowserWebview.stopLoading();
            binding.snapBrowserWebview.destroy();
            binding = null;
        }
        super.onDestroyView();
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

    private final class SnapBridge {
        @JavascriptInterface
        public void onMediaFound(final String url,
                                 final String title,
                                 final String mime,
                                 final String qualityHint) {
            recordMedia(url, title, mime, qualityHint);
        }
    }

    private static final class DetectedMedia {
        final String key;
        final String url;
        final String title;
        final String mime;
        final int resolution;
        volatile long sizeBytes;

        DetectedMedia(final String key,
                      final String url,
                      final String title,
                      final String mime,
                      final int resolution) {
            this.key = key;
            this.url = url;
            this.title = title;
            this.mime = mime;
            this.resolution = resolution;
        }
    }
}
