/*
 * Copyright (C) 2026 The MistOS Project
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.content.Context;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.UserHandle;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreference;

import com.android.launcher3.R;
import com.android.launcher3.util.RecentsPrivacyPrefs;

import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chooses the apps whose cards are blurred in Recents. Only the previews in Recents change: the
 * apps themselves, their windows and their screenshots stay as they are.
 */
public class RecentsPrivacyActivity extends FragmentActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.settings_activity);
        setActionBar(findViewById(R.id.action_bar));
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getActionBar().setDisplayHomeAsUpEnabled(true);

        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.content_frame, new AppsFragment())
                    .commit();
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** One switch per app and Android user, loaded off the main thread. */
    public static class AppsFragment extends PreferenceFragmentCompat {

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            final PreferenceScreen screen =
                    getPreferenceManager().createPreferenceScreen(requireContext());
            setPreferenceScreen(screen);

            final Context appContext = requireContext().getApplicationContext();
            UI_HELPER_EXECUTOR.execute(() -> {
                final List<AppEntry> apps = loadApps(appContext);
                MAIN_EXECUTOR.execute(() -> showApps(screen, apps));
            });
        }

        @Override
        public void onViewCreated(View view, @Nullable Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            final View listView = getListView();
            final int bottomPadding = listView.getPaddingBottom();
            listView.setOnApplyWindowInsetsListener((v, insets) -> {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
                        bottomPadding + insets.getSystemWindowInsetBottom());
                return insets.consumeSystemWindowInsets();
            });
            view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        }

        private void showApps(PreferenceScreen screen, List<AppEntry> apps) {
            if (!isAdded() || getPreferenceScreen() != screen) {
                return;
            }
            final Context context = getPreferenceManager().getContext();
            if (apps.isEmpty()) {
                final Preference empty = new Preference(context);
                empty.setTitle(R.string.recents_privacy_no_apps);
                empty.setSelectable(false);
                screen.addPreference(empty);
                return;
            }
            final Context appContext = context.getApplicationContext();
            for (AppEntry app : apps) {
                final SwitchPreference pref = new SwitchPreference(context);
                pref.setKey("recents_privacy_" + app.userId + "_" + app.packageName);
                pref.setPersistent(false);
                pref.setTitle(app.label);
                pref.setSummary(app.packageName);
                pref.setIcon(app.icon);
                pref.setChecked(RecentsPrivacyPrefs.isProtected(appContext, app.packageName,
                        app.userId));
                pref.setOnPreferenceChangeListener((preference, newValue) -> {
                    RecentsPrivacyPrefs.setProtected(appContext, app.packageName, app.userId,
                            (Boolean) newValue);
                    return true;
                });
                screen.addPreference(pref);
            }
        }

        /** Every app with a launcher entry, in every profile the user can see. */
        private static List<AppEntry> loadApps(Context context) {
            final List<AppEntry> result = new ArrayList<>();
            final LauncherApps launcherApps = context.getSystemService(LauncherApps.class);
            if (launcherApps == null) {
                return result;
            }
            final Map<String, AppEntry> found = new LinkedHashMap<>();
            for (UserHandle user : launcherApps.getProfiles()) {
                final List<LauncherActivityInfo> activities;
                try {
                    activities = launcherApps.getActivityList(null, user);
                } catch (SecurityException | IllegalStateException e) {
                    // A locked or inaccessible profile has nothing to list.
                    continue;
                }
                for (LauncherActivityInfo info : activities) {
                    final String packageName = info.getComponentName().getPackageName();
                    final int userId = user.getIdentifier();
                    final String key = userId + ":" + packageName;
                    if (found.containsKey(key)) {
                        continue;
                    }
                    Drawable icon = null;
                    try {
                        icon = info.getBadgedIcon(0);
                    } catch (RuntimeException e) {
                        // The app may be removed while the list is being built.
                    }
                    final CharSequence label = info.getLabel();
                    found.put(key, new AppEntry(packageName, userId,
                            label != null ? label.toString() : packageName, icon));
                }
            }
            result.addAll(found.values());
            final Collator collator = Collator.getInstance();
            result.sort((left, right) -> {
                int order = collator.compare(left.label, right.label);
                if (order == 0) {
                    order = left.packageName.compareTo(right.packageName);
                }
                return order != 0 ? order : Integer.compare(left.userId, right.userId);
            });
            return result;
        }

        private static final class AppEntry {
            final String packageName;
            final int userId;
            final String label;
            @Nullable final Drawable icon;

            AppEntry(String packageName, int userId, String label, @Nullable Drawable icon) {
                this.packageName = packageName;
                this.userId = userId;
                this.label = label;
                this.icon = icon;
            }
        }
    }
}
