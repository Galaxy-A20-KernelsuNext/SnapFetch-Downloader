package org.schabi.newpipe.fragments;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapterMenuWorkaround;
import androidx.preference.PreferenceManager;
import androidx.viewpager.widget.ViewPager;

import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.FragmentMainBinding;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.local.playlist.LocalPlaylistFragment;
import org.schabi.newpipe.settings.tabs.Tab;
import org.schabi.newpipe.util.KioskTranslator;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainFragment extends BaseFragment {
    private FragmentMainBinding binding;
    private SelectedTabsPagerAdapter pagerAdapter;

    private final List<Tab> tabsList = new ArrayList<>();
    private final List<String> tabLabels = new ArrayList<>();
    private final List<TextView> pillViews = new ArrayList<>();
    private int selectedIndex = 0;

    private SharedPreferences prefs;
    private boolean youtubeRestrictedModeEnabled;
    private String youtubeRestrictedModeEnabledKey;

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);

        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        youtubeRestrictedModeEnabledKey = getString(R.string.youtube_restricted_mode_enabled);
        youtubeRestrictedModeEnabled = prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_main, container, false);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);
        binding = FragmentMainBinding.bind(rootView);

        binding.pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(final int position) {
                selectedIndex = position;
                updatePillStyles();
                scrollPillIntoView(position);
            }
        });

        setupTabs();
    }

    @Override
    public void onResume() {
        super.onResume();
        final boolean newRestricted = prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
        if (youtubeRestrictedModeEnabled != newRestricted) {
            youtubeRestrictedModeEnabled = newRestricted;
            setupTabs();
        } else {
            applyPillsBarTheme();
            updatePillStyles();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (binding != null) {
            binding.pager.setAdapter(null);
            binding = null;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        inflater.inflate(R.menu.menu_main_fragment, menu);

        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == R.id.action_search) {
            try {
                NavigationHelper.openSearchFragment(getFM(),
                        ServiceHelper.getSelectedServiceId(activity), "");
            } catch (final Exception e) {
                ErrorUtil.showUiErrorSnackbar(this, "Opening search fragment", e);
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void setupTabs() {
        tabsList.clear();
        tabLabels.clear();

        final Context ctx = requireContext();
        final int serviceId = ServiceHelper.getSelectedServiceId(ctx);

        try {
            final StreamingService service = NewPipe.getService(serviceId);
            final List<String> kiosks = new ArrayList<>(
                    service.getKioskList().getAvailableKiosks());

            String trendingId = null;
            for (final String ks : kiosks) {
                if (ks == null) {
                    continue;
                }
                final String lower = ks.toLowerCase(Locale.ROOT);
                if ("trending".equals(lower)
                        || (lower.contains("trending")
                        && !lower.contains("music")
                        && !lower.contains("gaming")
                        && !lower.contains("movie")
                        && !lower.contains("podcast"))) {
                    trendingId = ks;
                    break;
                }
            }

            if (trendingId != null) {
                tabsList.add(new Tab.KioskTab(serviceId, trendingId));
            } else {
                tabsList.add(new Tab.DefaultKioskTab());
            }
            tabLabels.add("For you");

            for (final String ks : kiosks) {
                if (ks == null || ks.equals(trendingId)) {
                    continue;
                }
                final String lower = ks.toLowerCase(Locale.ROOT);
                if (lower.contains("gaming") || lower.contains("podcast")) {
                    continue;
                }
                tabsList.add(new Tab.KioskTab(serviceId, ks));
                if (lower.contains("music")) {
                    tabLabels.add("Music");
                } else if (lower.contains("movie")) {
                    tabLabels.add("Movies");
                } else if ("live".equals(lower)) {
                    tabLabels.add("Live");
                } else {
                    tabLabels.add(KioskTranslator.getTranslatedKioskName(ks, ctx));
                }
            }
        } catch (final Exception e) {
            tabsList.add(new Tab.DefaultKioskTab());
            tabLabels.add("For you");
        }

        tabsList.add(new Tab.SubscriptionsTab());
        tabLabels.add("Subscriptions");

        tabsList.add(new Tab.BookmarksTab());
        tabLabels.add("Saved");

        if (pagerAdapter == null || !pagerAdapter.sameTabs(tabsList)) {
            pagerAdapter = new SelectedTabsPagerAdapter(ctx, getChildFragmentManager(), tabsList);
        }

        binding.pager.setAdapter(null);
        binding.pager.setAdapter(pagerAdapter);

        selectedIndex = 0;
        buildPillChips();
        applyPillsBarTheme();
        updatePillStyles();
    }

    private void buildPillChips() {
        if (binding == null) {
            return;
        }
        binding.snapHomePills.removeAllViews();
        pillViews.clear();

        final Context ctx = requireContext();
        for (int i = 0; i < tabLabels.size(); i++) {
            final int pos = i;
            final TextView pill = new TextView(ctx);
            pill.setText(tabLabels.get(i));
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding((int) dpToPx(16), (int) dpToPx(8), (int) dpToPx(16), (int) dpToPx(8));

            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd((int) dpToPx(8));
            pill.setLayoutParams(lp);
            pill.setOnClickListener(v -> {
                if (binding != null) {
                    binding.pager.setCurrentItem(pos, true);
                }
            });

            pillViews.add(pill);
            binding.snapHomePills.addView(pill);
        }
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

    private void applyPillsBarTheme() {
        if (binding == null || prefs == null) {
            return;
        }
        final Context ctx = requireContext();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final String themeKey = prefs.getString(getString(R.string.theme_key), "");
        final String nightKey = prefs.getString(getString(R.string.night_theme_key), "");
        final boolean isBlack = !isLight
                && (getString(R.string.black_theme_key).equals(themeKey)
                || (getString(R.string.auto_device_theme_key).equals(themeKey)
                && getString(R.string.black_theme_key).equals(nightKey)));

        final int accent = getAccentColor();
        final int bg = isLight ? blendColors(Color.WHITE, accent, 0.03f)
                : (isBlack ? Color.BLACK : blendColors(Color.parseColor("#0D1117"), accent, 0.05f));
        binding.snapHomePillsBar.setBackgroundColor(bg);
    }

    private void updatePillStyles() {
        if (binding == null || getContext() == null) {
            return;
        }
        final int accent = getAccentColor();
        final boolean isLight = ThemeHelper.isLightThemeSelected(requireContext());
        final int activeBg = accent;
        final int activeText = Color.WHITE;
        final int inactiveBg = isLight
                ? Color.argb(22, Color.red(accent), Color.green(accent), Color.blue(accent))
                : Color.argb(32, Color.red(accent), Color.green(accent), Color.blue(accent));
        final int inactiveText = isLight ? Color.parseColor("#1F2937") : Color.parseColor("#E5E7EB");

        for (int i = 0; i < pillViews.size(); i++) {
            final boolean isSel = i == selectedIndex;
            final TextView pill = pillViews.get(i);
            pill.setTextColor(isSel ? activeText : inactiveText);
            final GradientDrawable gd = new GradientDrawable();
            gd.setColor(isSel ? activeBg : inactiveBg);
            gd.setCornerRadius(dpToPx(20));
            pill.setBackground(gd);
        }
    }

    private void scrollPillIntoView(final int position) {
        if (binding == null || position < 0 || position >= pillViews.size()) {
            return;
        }
        final TextView target = pillViews.get(position);
        binding.snapHomePillsBar.post(() -> {
            if (binding != null) {
                final int x = target.getLeft() - (binding.snapHomePillsBar.getWidth() / 2)
                        + (target.getWidth() / 2);
                binding.snapHomePillsBar.smoothScrollTo(Math.max(0, x), 0);
            }
        });
    }

    private float dpToPx(final float dp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                requireContext().getResources().getDisplayMetrics());
    }

    public void commitPlaylistTabs() {
        if (pagerAdapter != null) {
            pagerAdapter.getLocalPlaylistFragments()
                    .stream()
                    .forEach(LocalPlaylistFragment::saveImmediate);
        }
    }

    public static final class SelectedTabsPagerAdapter
            extends FragmentStatePagerAdapterMenuWorkaround {
        private final Context context;
        private final List<Tab> internalTabsList;
        private final List<LocalPlaylistFragment> localPlaylistFragments = new ArrayList<>();

        private SelectedTabsPagerAdapter(final Context context,
                                         final FragmentManager fragmentManager,
                                         final List<Tab> tabsList) {
            super(fragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
            this.context = context;
            this.internalTabsList = new ArrayList<>(tabsList);
        }

        @NonNull
        @Override
        public Fragment getItem(final int position) {
            final Tab tab = internalTabsList.get(position);
            final Fragment fragment;
            try {
                fragment = tab.getFragment(context);
            } catch (final Throwable t) {
                return new BlankFragment(new ErrorInfo(t, UserAction.GETTING_MAIN_SCREEN_TAB,
                        "Tab " + tab.getClass().getSimpleName() + ":" + tab.getTabName(context)));
            }

            if (fragment instanceof BaseFragment) {
                ((BaseFragment) fragment).useAsFrontPage(true);
            }
            if (fragment instanceof LocalPlaylistFragment) {
                localPlaylistFragments.add((LocalPlaylistFragment) fragment);
            }
            return fragment;
        }

        public List<LocalPlaylistFragment> getLocalPlaylistFragments() {
            return localPlaylistFragments;
        }

        @Override
        public int getItemPosition(@NonNull final Object object) {
            return POSITION_NONE;
        }

        @Override
        public int getCount() {
            return internalTabsList.size();
        }

        public boolean sameTabs(final List<Tab> tabsToCompare) {
            return internalTabsList.equals(tabsToCompare);
        }
    }
}
