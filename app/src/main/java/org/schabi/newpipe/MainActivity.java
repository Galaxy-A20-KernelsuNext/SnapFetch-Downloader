package org.schabi.newpipe;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentContainerView;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.schabi.newpipe.databinding.ActivityMainBinding;
import org.schabi.newpipe.databinding.ToolbarLayoutBinding;
import org.schabi.newpipe.download.SnapFetchBrowserFragment;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.comments.CommentsInfoItem;
import org.schabi.newpipe.fragments.BackPressable;
import org.schabi.newpipe.fragments.MainFragment;
import org.schabi.newpipe.fragments.detail.VideoDetailFragment;
import org.schabi.newpipe.fragments.list.comments.CommentRepliesFragment;
import org.schabi.newpipe.fragments.list.search.SearchFragment;
import org.schabi.newpipe.local.feed.FeedFragment;
import org.schabi.newpipe.local.feed.notifications.NotificationWorker;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.event.OnKeyDownListener;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.settings.migration.MigrationManager;
import org.schabi.newpipe.util.Constants;
import org.schabi.newpipe.util.DeviceUtils;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.PermissionHelper;
import org.schabi.newpipe.util.SerializedCache;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.StateSaver;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.util.urlfinder.UrlFinder;
import org.schabi.newpipe.views.FocusOverlayView;

import java.util.Objects;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    @SuppressWarnings("ConstantConditions")
    public static final boolean DEBUG = !BuildConfig.BUILD_TYPE.equals("release");

    public static final String KEY_IS_IN_BACKGROUND = "is_in_background";
    public static final String PREF_ACCENT_COLOR = "snapfetch_accent_color";
    public static final String DEFAULT_ACCENT_HEX = "#E51937";
    public static final String EXTRA_OPEN_BROWSER_URL = "snapfetch_open_browser_url";
    private static final int MENU_ID_PASTE_URL = 9901;

    private ActivityMainBinding mainBinding;
    private ToolbarLayoutBinding toolbarLayoutBinding;
    private BroadcastReceiver broadcastReceiver;
    private SharedPreferences sharedPreferences;
    private SharedPreferences.Editor sharedPrefEditor;
    private boolean updatingNavSelection = false;

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(this);
        sharedPrefEditor = sharedPreferences.edit();

        if (!sharedPreferences.getBoolean("snapfetch_defaults_v2", false)) {
            sharedPrefEditor
                    .putBoolean("snapfetch_defaults_v2", true)
                    .putString(getString(R.string.list_view_mode_key),
                            getString(R.string.list_view_mode_card_key))
                    .putString(getString(R.string.content_country_key), "BD")
                    .apply();
        }

        Localization.migrateAppLanguageSettingIfNecessary(getApplicationContext());
        ThemeHelper.setDayNightMode(this);
        ThemeHelper.setTheme(this, ServiceHelper.getSelectedServiceId(this));

        if (DeviceUtils.supportsWebView()) {
            try {
                new WebView(this);
            } catch (final Throwable e) {
                if (DEBUG) {
                    Log.e(TAG, "Failed to create WebView", e);
                }
            }
        }

        super.onCreate(savedInstanceState);

        mainBinding = ActivityMainBinding.inflate(getLayoutInflater());
        toolbarLayoutBinding = mainBinding.toolbarLayout;
        setContentView(mainBinding.getRoot());

        setSupportActionBar(toolbarLayoutBinding.toolbar);
        toolbarLayoutBinding.snapBrandLogo.setImageBitmap(createSnapBrandBitmap());
        setupBottomNavigation();
        applySnapFetchChromeTheme();

        getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new FragmentManager.FragmentLifecycleCallbacks() {
                    @Override
                    public void onFragmentResumed(@NonNull final FragmentManager fm,
                                                  @NonNull final Fragment f) {
                        updateNavigationAndChrome();
                    }
                }, false);

        if (getSupportFragmentManager().getBackStackEntryCount() == 0) {
            initFragments();
        }

        if (DeviceUtils.isTv(this)) {
            FocusOverlayView.setupFocusObserver(this);
        }
        openMiniPlayerUponPlayerStarted();

        if (PermissionHelper.checkPostNotificationsPermission(this,
                PermissionHelper.POST_NOTIFICATIONS_REQUEST_CODE)) {
            NotificationWorker.initialize(this);
        }

        MigrationManager.showUserInfoIfPresent(this);
    }

    private Bitmap createSnapBrandBitmap() {
        final int size = Math.round(32 * getResources().getDisplayMetrics().density);
        final Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setShader(new LinearGradient(0, 0, size, size,
                Color.parseColor("#FF2E43"), Color.parseColor("#FF6B35"),
                Shader.TileMode.CLAMP));
        final float r = size * 0.24f;
        c.drawRoundRect(new RectF(0, 0, size, size), r, r, p);

        p.setShader(null);
        p.setColor(Color.WHITE);
        final Path play = new Path();
        play.moveTo(size * 0.34f, size * 0.24f);
        play.lineTo(size * 0.78f, size * 0.50f);
        play.lineTo(size * 0.34f, size * 0.76f);
        play.close();
        c.drawPath(play, p);

        p.setColor(Color.parseColor("#FF2E43"));
        final Path bolt = new Path();
        bolt.moveTo(size * 0.51f, size * 0.34f);
        bolt.lineTo(size * 0.41f, size * 0.51f);
        bolt.lineTo(size * 0.49f, size * 0.51f);
        bolt.lineTo(size * 0.46f, size * 0.66f);
        bolt.lineTo(size * 0.58f, size * 0.48f);
        bolt.lineTo(size * 0.50f, size * 0.48f);
        bolt.close();
        c.drawPath(bolt, p);

        return bmp;
    }

    @Override
    public void setTitle(final CharSequence title) {
        final Fragment f = getSupportFragmentManager().findFragmentById(R.id.fragment_holder);
        if (f instanceof MainFragment) {
            super.setTitle("");
            if (toolbarLayoutBinding != null) {
                toolbarLayoutBinding.toolbar.setTitle("");
            }
            return;
        }
        super.setTitle(title);
    }

    public int getSnapAccentColor() {
        final String hex = sharedPreferences != null
                ? sharedPreferences.getString(PREF_ACCENT_COLOR, DEFAULT_ACCENT_HEX)
                : DEFAULT_ACCENT_HEX;
        try {
            return Color.parseColor(hex);
        } catch (final Exception e) {
            return Color.parseColor(DEFAULT_ACCENT_HEX);
        }
    }

    private static int blendColors(final int base, final int tint, final float ratio) {
        final float inv = 1f - ratio;
        final int r = Math.round(Color.red(base) * inv + Color.red(tint) * ratio);
        final int g = Math.round(Color.green(base) * inv + Color.green(tint) * ratio);
        final int b = Math.round(Color.blue(base) * inv + Color.blue(tint) * ratio);
        return Color.rgb(r, g, b);
    }

    private void applySnapFetchChromeTheme() {
        if (mainBinding == null || toolbarLayoutBinding == null) {
            return;
        }
        final boolean isLight = ThemeHelper.isLightThemeSelected(this);
        final String themeKey = sharedPreferences.getString(getString(R.string.theme_key), "");
        final String nightKey = sharedPreferences.getString(getString(R.string.night_theme_key), "");
        final boolean isBlack = !isLight
                && (getString(R.string.black_theme_key).equals(themeKey)
                || (getString(R.string.auto_device_theme_key).equals(themeKey)
                && getString(R.string.black_theme_key).equals(nightKey)));

        final int accent = getSnapAccentColor();
        final int chromeBg = isLight ? blendColors(Color.WHITE, accent, 0.03f)
                : (isBlack ? Color.BLACK : blendColors(Color.parseColor("#0D1117"), accent, 0.05f));
        final int pageBg = isLight ? blendColors(Color.parseColor("#F6F8FB"), accent, 0.03f)
                : (isBlack ? Color.BLACK : blendColors(Color.parseColor("#0D1117"), accent, 0.03f));
        final int textPrimary = isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6");
        final int navInactive = isLight ? Color.parseColor("#6B7280") : Color.parseColor("#8B949E");

        getWindow().setStatusBarColor(chromeBg);
        getWindow().setNavigationBarColor(chromeBg);
        final WindowInsetsControllerCompat insets =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (insets != null) {
            insets.setAppearanceLightStatusBars(isLight);
            insets.setAppearanceLightNavigationBars(isLight);
        }

        mainBinding.getRoot().setBackgroundColor(pageBg);
        mainBinding.fragmentHolder.setBackgroundColor(pageBg);
        toolbarLayoutBinding.toolbar.setBackgroundColor(chromeBg);
        toolbarLayoutBinding.toolbar.setTitleTextColor(textPrimary);
        toolbarLayoutBinding.toolbar.setSubtitleTextColor(navInactive);
        toolbarLayoutBinding.snapBrandTitle.setTextColor(textPrimary);

        mainBinding.snapBottomNav.setBackgroundColor(chromeBg);

        final int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        final ColorStateList navColors = new ColorStateList(states, new int[]{accent, navInactive});
        mainBinding.snapBottomNav.setItemIconTintList(navColors);
        mainBinding.snapBottomNav.setItemTextColor(navColors);
        mainBinding.snapBottomNav.setItemActiveIndicatorColor(
                ColorStateList.valueOf(Color.argb(30,
                        Color.red(accent), Color.green(accent), Color.blue(accent))));
    }

    private void setupBottomNavigation() {
        mainBinding.snapBottomNav.setOnItemSelectedListener(item -> {
            if (updatingNavSelection) {
                return true;
            }
            final int id = item.getItemId();
            final FragmentManager fm = getSupportFragmentManager();
            if (id == R.id.nav_home) {
                NavigationHelper.gotoMainFragment(fm);
                return true;
            } else if (id == R.id.nav_subs) {
                NavigationHelper.openFeedFragment(fm);
                return true;
            } else if (id == R.id.nav_browser) {
                openSnapBrowser(null);
                return true;
            } else if (id == R.id.nav_downloads) {
                NavigationHelper.openDownloads(this);
                return false;
            } else if (id == R.id.nav_settings) {
                NavigationHelper.openSettings(this);
                return false;
            }
            return false;
        });
    }

    private void openSnapBrowser(@Nullable final String url) {
        final FragmentManager fm = getSupportFragmentManager();
        final Fragment existing = fm.findFragmentById(R.id.fragment_holder);
        if (existing instanceof SnapFetchBrowserFragment) {
            if (!TextUtils.isEmpty(url)) {
                ((SnapFetchBrowserFragment) existing).loadUrlInput(url);
            }
            return;
        }
        fm.beginTransaction()
                .replace(R.id.fragment_holder, SnapFetchBrowserFragment.newInstance(url),
                        "SNAP_BROWSER")
                .addToBackStack("SNAP_BROWSER")
                .commit();
    }

    private void showPasteUrlDialog() {
        String prefill = "";
        try {
            final ClipboardManager cm =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                final ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0
                        && clip.getItemAt(0).getText() != null) {
                    final String found = UrlFinder.firstUrlFromInput(
                            clip.getItemAt(0).getText().toString());
                    if (found != null) {
                        prefill = found;
                    }
                }
            }
        } catch (final Exception ignored) {
        }

        final EditText input = new EditText(this);
        input.setHint("Paste YouTube / social / video link...");
        input.setSingleLine(true);
        if (!prefill.isEmpty()) {
            input.setText(prefill);
            input.setSelection(prefill.length());
        }
        final int pad = (int) (18 * getResources().getDisplayMetrics().density);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Fetch Video Link")
                .setView(wrap)
                .setPositiveButton("Fetch", (d, w) -> {
                    final String raw = input.getText().toString().trim();
                    final String url = UrlFinder.firstUrlFromInput(raw);
                    if (TextUtils.isEmpty(url)) {
                        Toast.makeText(this, "Enter a valid link", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final Intent i = new Intent(this, RouterActivity.class);
                    i.setAction(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, url);
                    startActivity(i);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        sharedPrefEditor.putBoolean(KEY_IS_IN_BACKGROUND, false).apply();
    }

    @Override
    protected void onStop() {
        super.onStop();
        sharedPrefEditor.putBoolean(KEY_IS_IN_BACKGROUND, true).apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (!isChangingConfigurations()) {
            StateSaver.clearStateFiles();
        }
        if (broadcastReceiver != null) {
            unregisterReceiver(broadcastReceiver);
        }
    }

    @Override
    protected void onResume() {
        Localization.initPrettyTime(Localization.resolvePrettyTime());
        super.onResume();

        if (sharedPreferences.getBoolean(Constants.KEY_THEME_CHANGE, false)) {
            sharedPrefEditor.putBoolean(Constants.KEY_THEME_CHANGE, false).apply();
            ActivityCompat.recreate(this);
            return;
        }

        if (sharedPreferences.getBoolean(Constants.KEY_MAIN_PAGE_CHANGE, false)) {
            sharedPrefEditor.putBoolean(Constants.KEY_MAIN_PAGE_CHANGE, false).apply();
            NavigationHelper.openMainActivity(this);
            return;
        }

        applySnapFetchChromeTheme();
        updateNavigationAndChrome();
    }

    @Override
    protected void onNewIntent(final Intent intent) {
        if (intent != null) {
            final String action = intent.getAction();
            if ((action != null && action.equals(Intent.ACTION_MAIN))
                    && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                return;
            }
        }
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    public boolean onKeyDown(final int keyCode, final KeyEvent event) {
        final Fragment fragment = getSupportFragmentManager()
                .findFragmentById(R.id.fragment_player_holder);
        if (fragment instanceof OnKeyDownListener
                && !bottomSheetHiddenOrCollapsed()) {
            return ((OnKeyDownListener) fragment).onKeyDown(keyCode)
                    || super.onKeyDown(keyCode, event);
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (bottomSheetHiddenOrCollapsed()) {
            final FragmentManager fm = getSupportFragmentManager();
            final Fragment fragment = fm.findFragmentById(R.id.fragment_holder);
            if (fragment instanceof BackPressable) {
                if (((BackPressable) fragment).onBackPressed()) {
                    return;
                }
            } else if (fragment instanceof CommentRepliesFragment) {
                openDetailFragmentFromCommentReplies(fm, false);
            }
        } else {
            final Fragment fragmentPlayer = getSupportFragmentManager()
                    .findFragmentById(R.id.fragment_player_holder);
            if (fragmentPlayer instanceof BackPressable) {
                if (!((BackPressable) fragmentPlayer).onBackPressed()) {
                    BottomSheetBehavior.from(mainBinding.fragmentPlayerHolder)
                            .setState(BottomSheetBehavior.STATE_COLLAPSED);
                }
                return;
            }
        }

        if (getSupportFragmentManager().getBackStackEntryCount() == 1) {
            finish();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(final int requestCode,
                                           @NonNull final String[] permissions,
                                           @NonNull final int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        for (final int i : grantResults) {
            if (i == PackageManager.PERMISSION_DENIED) {
                return;
            }
        }
        switch (requestCode) {
            case PermissionHelper.DOWNLOADS_REQUEST_CODE:
                NavigationHelper.openDownloads(this);
                break;
            case PermissionHelper.DOWNLOAD_DIALOG_REQUEST_CODE:
                final Fragment fragment = getSupportFragmentManager()
                        .findFragmentById(R.id.fragment_player_holder);
                if (fragment instanceof VideoDetailFragment) {
                    ((VideoDetailFragment) fragment).openDownloadDialog();
                }
                break;
            case PermissionHelper.POST_NOTIFICATIONS_REQUEST_CODE:
                NotificationWorker.initialize(this);
                break;
        }
    }

    private void onHomeButtonPressed() {
        final FragmentManager fm = getSupportFragmentManager();
        final Fragment fragment = fm.findFragmentById(R.id.fragment_holder);

        if (fragment instanceof CommentRepliesFragment) {
            openDetailFragmentFromCommentReplies(fm, true);
        } else if (!NavigationHelper.tryGotoSearchFragment(fm)) {
            NavigationHelper.gotoMainFragment(fm);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        super.onCreateOptionsMenu(menu);

        final Fragment fragment =
                getSupportFragmentManager().findFragmentById(R.id.fragment_holder);
        if (!(fragment instanceof SearchFragment)) {
            toolbarLayoutBinding.toolbarSearchContainer.getRoot().setVisibility(View.GONE);
        }

        if (menu.findItem(MENU_ID_PASTE_URL) == null && !(fragment instanceof SearchFragment)) {
            final MenuItem pasteItem = menu.add(Menu.NONE, MENU_ID_PASTE_URL, Menu.NONE,
                    "Paste Link");
            pasteItem.setIcon(R.drawable.snap_ic_link);
            pasteItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }

        final ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(false);
        }

        updateNavigationAndChrome();
        tintToolbarIcons(menu);

        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(final Menu menu) {
        tintToolbarIcons(menu);
        return super.onPrepareOptionsMenu(menu);
    }

    private void tintToolbarIcons(@Nullable final Menu menu) {
        final boolean isLight = ThemeHelper.isLightThemeSelected(this);
        final int iconColor = isLight ? Color.parseColor("#111827") : Color.parseColor("#F3F4F6");

        final Drawable navIcon = toolbarLayoutBinding.toolbar.getNavigationIcon();
        if (navIcon != null) {
            navIcon.setColorFilter(iconColor, PorterDuff.Mode.SRC_ATOP);
        }
        if (menu != null) {
            for (int i = 0; i < menu.size(); i++) {
                final Drawable icon = menu.getItem(i).getIcon();
                if (icon != null) {
                    icon.mutate().setColorFilter(iconColor, PorterDuff.Mode.SRC_ATOP);
                }
            }
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull final MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onHomeButtonPressed();
            return true;
        }
        if (item.getItemId() == MENU_ID_PASTE_URL) {
            showPasteUrlDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void initFragments() {
        StateSaver.clearStateFiles();
        if (getIntent() != null && (getIntent().hasExtra(Constants.KEY_LINK_TYPE)
                || getIntent().hasExtra(EXTRA_OPEN_BROWSER_URL))) {
            if (getSupportFragmentManager().getBackStackEntryCount() == 0) {
                NavigationHelper.openMainFragment(getSupportFragmentManager());
            }
            handleIntent(getIntent());
        } else {
            NavigationHelper.gotoMainFragment(getSupportFragmentManager());
        }
    }

    private void updateNavigationAndChrome() {
        if (getSupportActionBar() == null || mainBinding == null) {
            return;
        }

        final Fragment fragment = getSupportFragmentManager()
                .findFragmentById(R.id.fragment_holder);
        final boolean isHome = fragment instanceof MainFragment;
        final boolean isSearch = fragment instanceof SearchFragment;
        final boolean isBrowser = fragment instanceof SnapFetchBrowserFragment;

        toolbarLayoutBinding.getRoot().setVisibility(isBrowser ? View.GONE : View.VISIBLE);
        mainBinding.snapTopDivider.setVisibility(isBrowser ? View.GONE : View.VISIBLE);
        toolbarLayoutBinding.snapBrandContainer.setVisibility(
                isHome && !isSearch ? View.VISIBLE : View.GONE);
        toolbarLayoutBinding.snapBrandLogo.setVisibility(View.VISIBLE);

        final float d = getResources().getDisplayMetrics().density;
        if (isHome) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(false);
            getSupportActionBar().setDisplayShowTitleEnabled(false);
            getSupportActionBar().setTitle("");
            toolbarLayoutBinding.toolbar.setTitle("");
            toolbarLayoutBinding.toolbar.setNavigationIcon(null);
            toolbarLayoutBinding.toolbar.setContentInsetsRelative((int) (14 * d), (int) (8 * d));
        } else {
            getSupportActionBar().setDisplayShowTitleEnabled(true);
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            toolbarLayoutBinding.toolbar.setContentInsetsRelative((int) (4 * d), (int) (8 * d));
            toolbarLayoutBinding.toolbar.setNavigationOnClickListener(v -> onHomeButtonPressed());
        }

        mainBinding.snapBottomNav.setVisibility(isSearch ? View.GONE : View.VISIBLE);
        mainBinding.snapBottomDivider.setVisibility(isSearch ? View.GONE : View.VISIBLE);

        updatingNavSelection = true;
        if (isHome) {
            mainBinding.snapBottomNav.setSelectedItemId(R.id.nav_home);
        } else if (fragment instanceof FeedFragment) {
            mainBinding.snapBottomNav.setSelectedItemId(R.id.nav_subs);
        } else if (isBrowser) {
            mainBinding.snapBottomNav.setSelectedItemId(R.id.nav_browser);
        }
        updatingNavSelection = false;
        tintToolbarIcons(toolbarLayoutBinding.toolbar.getMenu());
    }

    private void handleIntent(final Intent intent) {
        try {
            if (intent.hasExtra(EXTRA_OPEN_BROWSER_URL)) {
                openSnapBrowser(intent.getStringExtra(EXTRA_OPEN_BROWSER_URL));
                return;
            }
            if (intent.hasExtra(Constants.KEY_LINK_TYPE)) {
                final String url = intent.getStringExtra(Constants.KEY_URL);
                final int serviceId = intent.getIntExtra(Constants.KEY_SERVICE_ID, 0);
                String title = intent.getStringExtra(Constants.KEY_TITLE);
                if (title == null) {
                    title = "";
                }

                final StreamingService.LinkType linkType = ((StreamingService.LinkType) intent
                        .getSerializableExtra(Constants.KEY_LINK_TYPE));
                assert linkType != null;
                switch (linkType) {
                    case STREAM:
                        final String intentCacheKey = intent.getStringExtra(
                                Player.PLAY_QUEUE_KEY);
                        final PlayQueue playQueue = intentCacheKey != null
                                ? SerializedCache.getInstance()
                                .take(intentCacheKey, PlayQueue.class)
                                : null;

                        final boolean switchingPlayers = intent.getBooleanExtra(
                                VideoDetailFragment.KEY_SWITCHING_PLAYERS, false);
                        NavigationHelper.openVideoDetailFragment(
                                getApplicationContext(), getSupportFragmentManager(),
                                serviceId, url, title, playQueue, switchingPlayers);
                        break;
                    case CHANNEL:
                        NavigationHelper.openChannelFragment(getSupportFragmentManager(),
                                serviceId, url, title);
                        break;
                    case PLAYLIST:
                        NavigationHelper.openPlaylistFragment(getSupportFragmentManager(),
                                serviceId, url, title);
                        break;
                }
            } else if (intent.hasExtra(Constants.KEY_OPEN_SEARCH)) {
                String searchString = intent.getStringExtra(Constants.KEY_SEARCH_STRING);
                if (searchString == null) {
                    searchString = "";
                }
                final int serviceId = intent.getIntExtra(Constants.KEY_SERVICE_ID, 0);
                NavigationHelper.openSearchFragment(
                        getSupportFragmentManager(),
                        serviceId,
                        searchString);

            } else {
                NavigationHelper.gotoMainFragment(getSupportFragmentManager());
            }
        } catch (final Exception e) {
            ErrorUtil.showUiErrorSnackbar(this, "Handling intent", e);
        }
    }

    private void openMiniPlayerIfMissing() {
        final Fragment fragmentPlayer = getSupportFragmentManager()
                .findFragmentById(R.id.fragment_player_holder);
        if (fragmentPlayer == null) {
            NavigationHelper.showMiniPlayer(getSupportFragmentManager());
        }
    }

    private void openMiniPlayerUponPlayerStarted() {
        if (getIntent().getSerializableExtra(Constants.KEY_LINK_TYPE)
                == StreamingService.LinkType.STREAM) {
            return;
        }

        if (PlayerHolder.getInstance().isPlayerOpen()) {
            openMiniPlayerIfMissing();
        } else {
            broadcastReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(final Context context, final Intent intent) {
                    if (Objects.equals(intent.getAction(),
                            VideoDetailFragment.ACTION_PLAYER_STARTED)
                            && PlayerHolder.getInstance().isPlayerOpen()) {
                        openMiniPlayerIfMissing();
                        unregisterReceiver(broadcastReceiver);
                        broadcastReceiver = null;
                    }
                }
            };
            final IntentFilter intentFilter = new IntentFilter();
            intentFilter.addAction(VideoDetailFragment.ACTION_PLAYER_STARTED);
            ContextCompat.registerReceiver(this, broadcastReceiver, intentFilter,
                    ContextCompat.RECEIVER_EXPORTED);
            PlayerHolder.getInstance().tryBindIfNeeded(this);
        }
    }

    private void openDetailFragmentFromCommentReplies(
            @NonNull final FragmentManager fm,
            final boolean popBackStack
    ) {
        @Nullable final String fragmentUnderEntryName;
        if (fm.getBackStackEntryCount() < 2) {
            fragmentUnderEntryName = null;
        } else {
            fragmentUnderEntryName = fm.getBackStackEntryAt(fm.getBackStackEntryCount() - 2)
                    .getName();
        }

        @Nullable final CommentRepliesFragment repliesFragment =
                (CommentRepliesFragment) fm.findFragmentByTag(CommentRepliesFragment.TAG);
        @Nullable final CommentsInfoItem rootComment =
                repliesFragment == null ? null : repliesFragment.getCommentsInfoItem();

        if (popBackStack) {
            fm.popBackStackImmediate();
        }

        if (CommentRepliesFragment.TAG.equals(fragmentUnderEntryName)) {
            return;
        }

        final BottomSheetBehavior<FragmentContainerView> behavior = BottomSheetBehavior
                .from(mainBinding.fragmentPlayerHolder);
        if (behavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
            return;
        }

        behavior.addBottomSheetCallback(new BottomSheetBehavior.BottomSheetCallback() {
            @Override
            public void onStateChanged(@NonNull final View bottomSheet,
                                       final int newState) {
                if (newState == BottomSheetBehavior.STATE_EXPANDED) {
                    final Fragment detailFragment = fm.findFragmentById(
                            R.id.fragment_player_holder);
                    if (detailFragment instanceof VideoDetailFragment && rootComment != null) {
                        ((VideoDetailFragment) detailFragment).scrollToComment(rootComment);
                    }
                    behavior.removeBottomSheetCallback(this);
                }
            }

            @Override
            public void onSlide(@NonNull final View bottomSheet, final float slideOffset) {
            }
        });

        behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
    }

    private boolean bottomSheetHiddenOrCollapsed() {
        final BottomSheetBehavior<FragmentContainerView> bottomSheetBehavior =
                BottomSheetBehavior.from(mainBinding.fragmentPlayerHolder);

        final int sheetState = bottomSheetBehavior.getState();
        return sheetState == BottomSheetBehavior.STATE_HIDDEN
                || sheetState == BottomSheetBehavior.STATE_COLLAPSED;
    }
}
