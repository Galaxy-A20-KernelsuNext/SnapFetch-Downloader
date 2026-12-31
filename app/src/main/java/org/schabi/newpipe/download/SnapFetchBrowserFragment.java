package org.schabi.newpipe.download;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.RouterActivity;
import org.schabi.newpipe.databinding.SnapfetchBrowserFragmentBinding;
import org.schabi.newpipe.download.SnapExternalDownloadDialog.MediaOption;
import org.schabi.newpipe.fragments.BackPressable;
import org.schabi.newpipe.util.ThemeHelper;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SnapFetchBrowserFragment extends Fragment implements BackPressable {
    private static final String ARG_URL = "arg_url";
    private static final String DEFAULT_HOME = "https://www.google.com";
    private static final long MIN_VALID_MEDIA_BYTES = 600_000L;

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
            + "var scanActive=function(){"
            + "var vids=document.querySelectorAll('video,audio');"
            + "vids.forEach(function(el){"
            + "var rect=el.getBoundingClientRect();"
            + "if(el.tagName==='VIDEO'&&rect.width>0&&rect.width<160)return;"
            + "var s=el.currentSrc||el.src;"
            + "if(s)report(s,el.tagName==='AUDIO'?'audio/mp4':'video/mp4','');"
            + "el.querySelectorAll('source').forEach(function(srcEl){"
            + "if(srcEl.src)report(srcEl.src,srcEl.type||'video/mp4',srcEl.getAttribute('label')||'');"
            + "});"
            + "});"
            + "var og=document.querySelector('meta[property=\"og:video\"],meta[property=\"og:video:url\"]');"
            + "if(og)report(og.getAttribute('content'),'video/mp4','');"
            + "try{"
            + "for(var k in window){"
            + "if(k.indexOf('flashvars_')===0&&window[k]&&window[k].mediaDefinitions){"
            + "window[k].mediaDefinitions.forEach(function(md){"
            + "if(md&&md.videoUrl&&md.format==='mp4'){"
            + "report(md.videoUrl,'video/mp4',String(md.quality||''));"
            + "}"
            + "});"
            + "}"
            + "}"
            + "}catch(e){}"
            + "};"
            + "var origPlay=HTMLMediaElement.prototype.play;"
            + "HTMLMediaElement.prototype.play=function(){"
            + "try{var s=this.currentSrc||this.src;if(s)report(s,'video/mp4','');scanActive();}catch(e){}"
            + "return origPlay.apply(this,arguments);"
            + "};"
            + "setInterval(scanActive,2200);scanActive();"
            + "}catch(e){}})();";

    private SnapfetchBrowserFragmentBinding binding;
    private final Map<String, MediaOptionEntry> detectedByKey = new LinkedHashMap<>();
    private final ExecutorService probeExecutor = Executors.newFixedThreadPool(3);
    private String currentPageTitle = "Video";
    private String currentPageUrl = DEFAULT_HOME;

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
                    recordMedia(url, guessMime(url), "");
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

        binding.snapBrowserDownloadFab.setOnClickListener(v -> showDetectedMediaPopup());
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
                || lower.contains("doubleclick")
                || lower.contains("ads.")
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
                             @Nullable final String mime,
                             @Nullable final String qualityHint) {
        if (!isLikelyMediaUrl(url)) {
            return;
        }
        final String key = buildDedupKey(url);
        final MediaOptionEntry item;
        synchronized (detectedByKey) {
            if (detectedByKey.size() >= 10 || detectedByKey.containsKey(key)) {
                return;
            }
            final String cleanMime = !TextUtils.isEmpty(mime) ? mime : guessMime(url);
            int res = extractResolutionScore(url);
            if (res == 0 && !TextUtils.isEmpty(qualityHint)) {
                res = extractResolutionScore(qualityHint);
            }
            item = new MediaOptionEntry(key, url, cleanMime, res);
            detectedByKey.put(key, item);
        }
        probeMediaSizeAsync(item);
        if (isAdded()) {
            requireActivity().runOnUiThread(this::updateDownloadFab);
        }
    }

    private void probeMediaSizeAsync(@NonNull final MediaOptionEntry item) {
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

    private void showDetectedMediaPopup() {
        if (isYouTubeVideoUrl(currentPageUrl)) {
            final Intent i = new Intent(requireContext(), RouterActivity.class);
            i.setAction(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, currentPageUrl);
            startActivity(i);
            return;
        }

        final ArrayList<MediaOption> options = new ArrayList<>();
        synchronized (detectedByKey) {
            for (final MediaOptionEntry e : detectedByKey.values()) {
                options.add(new MediaOption(e.url, e.mime, e.resolution, e.sizeBytes));
            }
        }
        if (options.isEmpty()) {
            Toast.makeText(requireContext(),
                    "Play the video first so SnapFetch can detect its formats",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        String host = "";
        try {
            final String h = new URI(currentPageUrl).getHost();
            if (h != null) {
                host = h.replaceFirst("^www\\.", "");
            }
        } catch (final Exception ignored) {
        }

        SnapExternalDownloadDialog.newInstance(currentPageTitle, host, options)
                .show(getParentFragmentManager(), "snapExtDownload");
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
            if (!TextUtils.isEmpty(title)) {
                currentPageTitle = title;
            }
            recordMedia(url, mime, qualityHint);
        }
    }

    private static final class MediaOptionEntry {
        final String key;
        final String url;
        final String mime;
        final int resolution;
        volatile long sizeBytes;

        MediaOptionEntry(final String key,
                         final String url,
                         final String mime,
                         final int resolution) {
            this.key = key;
            this.url = url;
            this.mime = mime;
            this.resolution = resolution;
        }
    }
}
