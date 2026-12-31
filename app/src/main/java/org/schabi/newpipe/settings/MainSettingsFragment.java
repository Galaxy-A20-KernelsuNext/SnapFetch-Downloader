package org.schabi.newpipe.settings;

import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;

import java.util.ArrayList;
import java.util.List;

public class MainSettingsFragment extends BasePreferenceFragment {
    public static final boolean DEBUG = MainActivity.DEBUG;

    private SettingsActivity settingsActivity;

    @Override
    public void onCreatePreferences(final Bundle savedInstanceState, final String rootKey) {
        addPreferencesFromResourceRegistry();
        setHasOptionsMenu(true);

        final PreferenceScreen screen = getPreferenceScreen();
        final List<Preference> toRemove = new ArrayList<>();

        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            final Preference pref = screen.getPreference(i);
            final String frag = pref.getFragment() != null ? pref.getFragment() : "";

            if (frag.contains("DownloadSettingsFragment")) {
                pref.setTitle("Download Settings");
                pref.setSummary("Audio & Video folders, Direct Share & Threads");
            } else if (frag.contains("AppearanceSettingsFragment")) {
                pref.setTitle("Theme & Accent");
                pref.setSummary("Clean White, Dark, AMOLED Black & Accent Color");
            } else if (frag.contains("ContentSettingsFragment")) {
                pref.setTitle("Region & Language");
                pref.setSummary("Content country (BD), app language & playback");
            } else if (frag.contains("VideoAudioSettingsFragment")) {
                pref.setTitle("Player & Quality");
                pref.setSummary("Default resolution, background play & gestures");
            } else if (frag.contains("NotificationSettingsFragment")) {
                pref.setTitle("Notifications");
                pref.setSummary("Download progress & media alerts");
            } else {
                toRemove.add(pref);
            }
        }

        for (final Preference pref : toRemove) {
            screen.removePreference(pref);
        }

        defaultPreferences.edit().putBoolean(getString(R.string.update_app_key), false).apply();
    }

    @Override
    public void onCreateOptionsMenu(
            @NonNull final Menu menu,
            @NonNull final MenuInflater inflater
    ) {
        super.onCreateOptionsMenu(menu, inflater);

        settingsActivity = (SettingsActivity) getActivity();
        inflater.inflate(R.menu.menu_settings_main_fragment, menu);

        final MenuItem menuSearchItem = menu.getItem(0);
        if (settingsActivity != null) {
            settingsActivity.setMenuSearchItem(menuSearchItem);
            menuSearchItem.setOnMenuItemClickListener(ev -> {
                settingsActivity.setSearchActive(true);
                return true;
            });
        }
    }

    @Override
    public void onDestroy() {
        if (settingsActivity != null) {
            settingsActivity.setMenuSearchItem(null);
            settingsActivity = null;
        }
        super.onDestroy();
    }
}
