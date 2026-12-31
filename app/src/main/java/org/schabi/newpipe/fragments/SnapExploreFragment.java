package org.schabi.newpipe.fragments;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.RouterActivity;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ThemeHelper;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class SnapExploreFragment extends Fragment {
    private static final String ARG_CATEGORY = "arg_category";

    private static final LruCache<String, Bitmap> THUMB_CACHE = new LruCache<>(80);
    private static final ExecutorService IMG_EXECUTOR = Executors.newFixedThreadPool(4);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private final CompositeDisposable disposables = new CompositeDisposable();
    private final List<StreamInfoItem> items = new ArrayList<>();

    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerView;
    private ProgressBar loadingBar;
    private TextView statusView;
    private ExploreAdapter adapter;

    private String category = "foryou";
    private String currentQuery = "";
    private Page nextPage = null;
    private boolean isLoading = false;

    public static SnapExploreFragment newInstance(@NonNull final String category) {
        final SnapExploreFragment f = new SnapExploreFragment();
        final Bundle b = new Bundle();
        b.putString(ARG_CATEGORY, category);
        f.setArguments(b);
        return f;
    }

    @Override
    public void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            category = getArguments().getString(ARG_CATEGORY, "foryou");
        }
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        final Context ctx = requireContext();
        final FrameLayout root = new FrameLayout(ctx);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        swipeRefresh = new SwipeRefreshLayout(ctx);
        recyclerView = new RecyclerView(ctx);
        final LinearLayoutManager lm = new LinearLayoutManager(ctx);
        recyclerView.setLayoutManager(lm);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(0, (int) dpToPx(6), 0, (int) dpToPx(16));

        adapter = new ExploreAdapter();
        recyclerView.setAdapter(adapter);

        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull final RecyclerView rv, final int dx, final int dy) {
                if (dy > 0 && !isLoading && nextPage != null) {
                    final int visible = lm.getChildCount();
                    final int total = lm.getItemCount();
                    final int first = lm.findFirstVisibleItemPosition();
                    if ((visible + first) >= total - 4) {
                        loadMore();
                    }
                }
            }
        });

        swipeRefresh.addView(recyclerView);
        swipeRefresh.setOnRefreshListener(this::loadInitial);
        root.addView(swipeRefresh);

        loadingBar = new ProgressBar(ctx);
        final FrameLayout.LayoutParams lpLoad = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpLoad.gravity = Gravity.CENTER;
        loadingBar.setLayoutParams(lpLoad);
        root.addView(loadingBar);

        statusView = new TextView(ctx);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding((int) dpToPx(24), (int) dpToPx(24),
                (int) dpToPx(24), (int) dpToPx(24));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setVisibility(View.GONE);
        statusView.setOnClickListener(v -> loadInitial());
        final FrameLayout.LayoutParams lpStatus = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpStatus.gravity = Gravity.CENTER;
        statusView.setLayoutParams(lpStatus);
        root.addView(statusView);

        applyBackgroundTheme(root);
        loadInitial();

        return root;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void applyBackgroundTheme(@NonNull final View root) {
        final Context ctx = requireContext();
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final String themeKey = prefs.getString(getString(R.string.theme_key), "");
        final String nightKey = prefs.getString(getString(R.string.night_theme_key), "");
        final boolean isBlack = !isLight
                && (getString(R.string.black_theme_key).equals(themeKey)
                || (getString(R.string.auto_device_theme_key).equals(themeKey)
                && getString(R.string.black_theme_key).equals(nightKey)));

        final int accent = getAccentColor();
        final int bg = isLight ? blendColors(Color.parseColor("#F6F8FB"), accent, 0.03f)
                : (isBlack ? Color.BLACK : blendColors(Color.parseColor("#0D1117"), accent, 0.03f));
        root.setBackgroundColor(bg);
        swipeRefresh.setColorSchemeColors(accent);
    }

    private String buildQueryForRegion() {
        final SharedPreferences prefs =
                PreferenceManager.getDefaultSharedPreferences(requireContext());
        final String country = prefs.getString(getString(R.string.content_country_key), "BD");
        final boolean isBd = "BD".equalsIgnoreCase(country);

        switch (category) {
            case "music":
                return isBd ? "Bangla Hindi hit music video song" : "top hit music videos";
            case "news":
                return isBd ? "Bangladesh latest news today" : "breaking world news today";
            case "tech":
                return isBd ? "smartphone tech review Bangla" : "smartphone tech review";
            case "sports":
                return isBd ? "cricket football match highlights" : "sports match highlights";
            case "foryou":
            default:
                return isBd ? "Bangla new video vlog news song" : "popular videos today";
        }
    }

    private void loadInitial() {
        if (isLoading) {
            return;
        }
        isLoading = true;
        currentQuery = buildQueryForRegion();
        nextPage = null;

        if (items.isEmpty() && loadingBar != null) {
            loadingBar.setVisibility(View.VISIBLE);
        }
        if (statusView != null) {
            statusView.setVisibility(View.GONE);
        }

        disposables.clear();
        disposables.add(ExtractorHelper.searchFor(0, currentQuery, Collections.emptyList(), "")
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(searchInfo -> {
                    isLoading = false;
                    if (loadingBar != null) {
                        loadingBar.setVisibility(View.GONE);
                    }
                    if (swipeRefresh != null) {
                        swipeRefresh.setRefreshing(false);
                    }
                    items.clear();
                    for (final InfoItem ii : searchInfo.getRelatedItems()) {
                        if (ii instanceof StreamInfoItem) {
                            items.add((StreamInfoItem) ii);
                        }
                    }
                    nextPage = searchInfo.getNextPage();
                    if (adapter != null) {
                        adapter.notifyDataSetChanged();
                    }
                    if (items.isEmpty() && statusView != null) {
                        statusView.setText("No videos found. Tap to retry");
                        statusView.setVisibility(View.VISIBLE);
                    }
                }, throwable -> {
                    isLoading = false;
                    if (loadingBar != null) {
                        loadingBar.setVisibility(View.GONE);
                    }
                    if (swipeRefresh != null) {
                        swipeRefresh.setRefreshing(false);
                    }
                    if (items.isEmpty() && statusView != null) {
                        statusView.setText("Could not load feed.\nTap to retry");
                        statusView.setVisibility(View.VISIBLE);
                    }
                }));
    }

    private void loadMore() {
        if (isLoading || nextPage == null) {
            return;
        }
        isLoading = true;
        disposables.add(ExtractorHelper.getMoreSearchItems(
                        0, currentQuery, Collections.emptyList(), "", nextPage)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    isLoading = false;
                    final int oldSize = items.size();
                    for (final InfoItem ii : page.getItems()) {
                        if (ii instanceof StreamInfoItem) {
                            items.add((StreamInfoItem) ii);
                        }
                    }
                    nextPage = page.getNextPage();
                    if (adapter != null && items.size() > oldSize) {
                        adapter.notifyItemRangeInserted(oldSize, items.size() - oldSize);
                    }
                }, throwable -> isLoading = false));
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

    private float dpToPx(final float dp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                requireContext().getResources().getDisplayMetrics());
    }

    @Override
    public void onDestroyView() {
        disposables.clear();
        swipeRefresh = null;
        recyclerView = null;
        loadingBar = null;
        statusView = null;
        super.onDestroyView();
    }

    private final class ExploreAdapter extends RecyclerView.Adapter<ExploreHolder> {
        @NonNull
        @Override
        public ExploreHolder onCreateViewHolder(@NonNull final ViewGroup parent,
                                                final int viewType) {
            final Context ctx = parent.getContext();
            final LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.setPadding((int) dpToPx(12), (int) dpToPx(6),
                    (int) dpToPx(12), (int) dpToPx(12));

            final FrameLayout thumbBox = new FrameLayout(ctx);
            final int widthPx = ctx.getResources().getDisplayMetrics().widthPixels
                    - (int) dpToPx(24);
            final int heightPx = Math.round(widthPx * 9f / 16f);
            thumbBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, heightPx));
            final GradientDrawable thumbBg = new GradientDrawable();
            thumbBg.setColor(Color.parseColor("#1F242D"));
            thumbBg.setCornerRadius(dpToPx(14));
            thumbBox.setBackground(thumbBg);
            thumbBox.setClipToOutline(true);

            final ImageView thumb = new ImageView(ctx);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            thumbBox.addView(thumb);

            final TextView durationBadge = new TextView(ctx);
            durationBadge.setTextColor(Color.WHITE);
            durationBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            durationBadge.setTypeface(null, Typeface.BOLD);
            durationBadge.setPadding((int) dpToPx(6), (int) dpToPx(2),
                    (int) dpToPx(6), (int) dpToPx(2));
            final FrameLayout.LayoutParams durLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            durLp.gravity = Gravity.BOTTOM | Gravity.END;
            durLp.setMargins(0, 0, (int) dpToPx(8), (int) dpToPx(8));
            durationBadge.setLayoutParams(durLp);
            thumbBox.addView(durationBadge);

            card.addView(thumbBox);

            final LinearLayout infoRow = new LinearLayout(ctx);
            infoRow.setOrientation(LinearLayout.HORIZONTAL);
            infoRow.setGravity(Gravity.CENTER_VERTICAL);
            infoRow.setPadding(0, (int) dpToPx(10), 0, 0);

            final TextView avatar = new TextView(ctx);
            avatar.setGravity(Gravity.CENTER);
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            avatar.setTypeface(null, Typeface.BOLD);
            final LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(
                    (int) dpToPx(38), (int) dpToPx(38));
            avLp.gravity = Gravity.TOP;
            avatar.setLayoutParams(avLp);
            infoRow.addView(avatar);

            final LinearLayout textCol = new LinearLayout(ctx);
            textCol.setOrientation(LinearLayout.VERTICAL);
            final LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tcLp.setMarginStart((int) dpToPx(10));
            tcLp.setMarginEnd((int) dpToPx(8));
            textCol.setLayoutParams(tcLp);

            final TextView title = new TextView(ctx);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(title);

            final TextView meta = new TextView(ctx);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            meta.setMaxLines(1);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setPadding(0, (int) dpToPx(3), 0, 0);
            textCol.addView(meta);

            infoRow.addView(textCol);

            final TextView downloadBtn = new TextView(ctx);
            downloadBtn.setText("⬇");
            downloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            downloadBtn.setTypeface(null, Typeface.BOLD);
            downloadBtn.setGravity(Gravity.CENTER);
            downloadBtn.setLayoutParams(new LinearLayout.LayoutParams(
                    (int) dpToPx(38), (int) dpToPx(38)));
            infoRow.addView(downloadBtn);

            card.addView(infoRow);

            return new ExploreHolder(card, thumb, durationBadge, avatar, title, meta, downloadBtn);
        }

        @Override
        public void onBindViewHolder(@NonNull final ExploreHolder holder, final int position) {
            final StreamInfoItem item = items.get(position);
            final Context ctx = holder.itemView.getContext();
            final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
            final int accent = getAccentColor();

            holder.title.setText(item.getName());
            holder.title.setTextColor(isLight
                    ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6"));

            final StringBuilder metaSb = new StringBuilder();
            if (!TextUtils.isEmpty(item.getUploaderName())) {
                metaSb.append(item.getUploaderName());
            }
            if (item.getViewCount() >= 0) {
                if (metaSb.length() > 0) {
                    metaSb.append(" • ");
                }
                if (item.getStreamType() == StreamType.LIVE_STREAM) {
                    metaSb.append(Localization.shortWatchingCount(ctx, item.getViewCount()));
                } else {
                    metaSb.append(Localization.shortViewCount(ctx, item.getViewCount()));
                }
            }
            final String date = Localization.relativeTimeOrTextual(
                    ctx, item.getUploadDate(), item.getTextualUploadDate());
            if (!TextUtils.isEmpty(date)) {
                if (metaSb.length() > 0) {
                    metaSb.append(" • ");
                }
                metaSb.append(date);
            }
            holder.meta.setText(metaSb.toString());
            holder.meta.setTextColor(isLight
                    ? Color.parseColor("#6B7280") : Color.parseColor("#9CA3AF"));

            final String uploader = !TextUtils.isEmpty(item.getUploaderName())
                    ? item.getUploaderName().trim() : "V";
            holder.avatar.setText(uploader.substring(0, 1).toUpperCase(Locale.ROOT));
            holder.avatar.setTextColor(accent);
            final GradientDrawable avBg = new GradientDrawable();
            avBg.setShape(GradientDrawable.OVAL);
            avBg.setColor(Color.argb(28,
                    Color.red(accent), Color.green(accent), Color.blue(accent)));
            holder.avatar.setBackground(avBg);

            final GradientDrawable dlBg = new GradientDrawable();
            dlBg.setShape(GradientDrawable.OVAL);
            dlBg.setColor(Color.argb(22,
                    Color.red(accent), Color.green(accent), Color.blue(accent)));
            holder.downloadBtn.setBackground(dlBg);
            holder.downloadBtn.setTextColor(accent);

            final boolean isLive = item.getStreamType() == StreamType.LIVE_STREAM;
            if (isLive) {
                holder.durationBadge.setText("LIVE");
                final GradientDrawable db = new GradientDrawable();
                db.setColor(Color.parseColor("#E51937"));
                db.setCornerRadius(dpToPx(6));
                holder.durationBadge.setBackground(db);
                holder.durationBadge.setVisibility(View.VISIBLE);
            } else if (item.getDuration() > 0) {
                holder.durationBadge.setText(formatDuration(item.getDuration()));
                final GradientDrawable db = new GradientDrawable();
                db.setColor(Color.parseColor("#CC000000"));
                db.setCornerRadius(dpToPx(6));
                holder.durationBadge.setBackground(db);
                holder.durationBadge.setVisibility(View.VISIBLE);
            } else {
                holder.durationBadge.setVisibility(View.GONE);
            }

            final String thumbUrl = pickBestThumb(item.getThumbnails());
            holder.boundUrl = thumbUrl;
            holder.thumb.setImageDrawable(null);
            if (thumbUrl != null) {
                final Bitmap cached = THUMB_CACHE.get(thumbUrl);
                if (cached != null) {
                    holder.thumb.setImageBitmap(cached);
                } else {
                    IMG_EXECUTOR.execute(() -> {
                        final Bitmap bmp = downloadThumb(thumbUrl);
                        if (bmp != null) {
                            THUMB_CACHE.put(thumbUrl, bmp);
                            MAIN_HANDLER.post(() -> {
                                if (thumbUrl.equals(holder.boundUrl)) {
                                    holder.thumb.setImageBitmap(bmp);
                                }
                            });
                        }
                    });
                }
            }

            holder.itemView.setOnClickListener(v -> {
                if (isAdded()) {
                    NavigationHelper.openVideoDetailFragment(
                            ctx, requireActivity().getSupportFragmentManager(),
                            0, item.getUrl(), item.getName(), null, false);
                }
            });

            holder.downloadBtn.setOnClickListener(v -> {
                final Intent i = new Intent(ctx, RouterActivity.class);
                i.setAction(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, item.getUrl());
                startActivity(i);
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class ExploreHolder extends RecyclerView.ViewHolder {
        final ImageView thumb;
        final TextView durationBadge;
        final TextView avatar;
        final TextView title;
        final TextView meta;
        final TextView downloadBtn;
        String boundUrl;

        ExploreHolder(@NonNull final View itemView,
                      final ImageView thumb,
                      final TextView durationBadge,
                      final TextView avatar,
                      final TextView title,
                      final TextView meta,
                      final TextView downloadBtn) {
            super(itemView);
            this.thumb = thumb;
            this.durationBadge = durationBadge;
            this.avatar = avatar;
            this.title = title;
            this.meta = meta;
            this.downloadBtn = downloadBtn;
        }
    }

    @Nullable
    private static String pickBestThumb(@Nullable final List<Image> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        String best = null;
        int bestScore = -1;
        for (final Image img : list) {
            if (img == null || TextUtils.isEmpty(img.getUrl())) {
                continue;
            }
            final int score = Math.max(img.getWidth(), img.getHeight());
            if (best == null || score >= bestScore) {
                bestScore = score;
                best = img.getUrl();
            }
        }
        return best;
    }

    @Nullable
    private static Bitmap downloadThumb(@NonNull final String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT);
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                try (InputStream in = conn.getInputStream()) {
                    return BitmapFactory.decodeStream(in);
                }
            }
        } catch (final Exception ignored) {
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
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
}
