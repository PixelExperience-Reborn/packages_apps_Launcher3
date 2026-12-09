/*
 * Copyright (C) 2026 PixelExperience-Reborn
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.qsb

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import android.view.View
import androidx.core.net.toUri
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext

/**
 * The actions of the Pixel style search bars of the home screen and of all apps.
 *
 * Every action is returned only when an installed app handles it, so a search bar shows only the
 * buttons that open something.
 */
object QsbActions {

    const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    private const val TAG = "QsbActions"
    private const val VOICE_SEARCH_ACTION = "android.speech.action.WEB_SEARCH"
    /** The voice search shortcut that the Google app declares for launchers. */
    private const val GOOGLE_VOICE_SHORTCUT_ID = "voice_static_shortcut"
    private const val AI_MODE_URL = "https://www.google.com/search?udm=50"
    private const val LENS_URI = "google://lens"
    private const val LENS_APP_URI = "googleapp://lens"
    private const val LENS_PACKAGE = "com.google.ar.lens"
    private const val LENS_ACTIVITY = "com.google.vr.apps.ornament.app.lens.LensLauncherActivity"

    /**
     * The search engine of the search bars, the same one as the search widget of
     * [OseWidgetManager]: the configured one, or the default search package (the global search
     * activity) when none is configured.
     */
    @JvmStatic
    fun searchPackage(context: Context): String? =
        context.appComponent.getOseManager().oseInfo.value.pkg

    @JvmStatic fun isGoogle(pkg: String?): Boolean = pkg == GOOGLE_APP_PACKAGE

    /** Voice search of the search engine, or of any app that handles it without one. */
    @JvmStatic
    fun voiceSearchIntent(context: Context, pkg: String?): Intent? =
        Intent(VOICE_SEARCH_ACTION).apply { pkg?.let { setPackage(it) } }.resolvedBy(context)

    /** AI Mode is the Google search page with udm=50, opened in the Google app when it can. */
    @JvmStatic
    fun aiModeIntent(context: Context): Intent? {
        val page = Intent(Intent.ACTION_VIEW, AI_MODE_URL.toUri())
        return Intent(page).setPackage(GOOGLE_APP_PACKAGE).resolvedBy(context)
            ?: page.resolvedBy(context)
    }

    /** Visual search of the Google app, or the standalone Lens app when only it is installed. */
    @JvmStatic
    fun lensIntent(context: Context): Intent? =
        sequenceOf(
                Intent(Intent.ACTION_VIEW, LENS_URI.toUri()).setPackage(GOOGLE_APP_PACKAGE),
                Intent(Intent.ACTION_VIEW, LENS_APP_URI.toUri()).setPackage(GOOGLE_APP_PACKAGE),
                Intent.makeMainActivity(ComponentName(LENS_PACKAGE, LENS_ACTIVITY)),
            )
            .firstNotNullOfOrNull { it.resolvedBy(context) }

    /** A copy of [intent] ready to be started from the launcher. */
    @JvmStatic
    fun launchIntent(intent: Intent): Intent =
        Intent(intent)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /**
     * Starts [intent], an action of a search bar, from [view] of [activity]. Two actions of the
     * Google app are not started as they are, since the activities they resolve to close at once:
     * - voice search starts the voice search shortcut of the Google app instead, the one of the
     *   long press menu of its icon, which the system starts as the Google app itself. The public
     *   voice search action resolves to the hands-free activity of the Google app, which closes
     *   when the phone is not in hands-free use; it stays the fallback when the shortcut is gone.
     * - visual search is started for a result, by [StartForResultActivity]: the exported Lens
     *   activity closes when it does not know which app started it.
     */
    @JvmStatic
    fun start(activity: ActivityContext, view: View, intent: Intent, item: ItemInfo?) {
        if (isGoogleVoiceSearch(intent) && startGoogleVoiceShortcut(activity, view, item)) return
        if (isGoogleLens(intent)) {
            // No launch animation from the view: this activity draws nothing, Lens opens on it
            activity.startActivitySafely(
                null,
                StartForResultActivity.intentFor(view.context, intent),
                item,
            )
            return
        }
        activity.startActivitySafely(view, launchIntent(intent), item)
    }

    private fun isGoogleVoiceSearch(intent: Intent) =
        intent.action == VOICE_SEARCH_ACTION && intent.`package` == GOOGLE_APP_PACKAGE

    private fun isGoogleLens(intent: Intent) =
        intent.`package` == GOOGLE_APP_PACKAGE &&
            intent.dataString.let { it == LENS_URI || it == LENS_APP_URI }

    /** Starts the voice search shortcut of the Google app, false when it cannot be started. */
    private fun startGoogleVoiceShortcut(
        activity: ActivityContext,
        view: View,
        item: ItemInfo?,
    ): Boolean {
        val launcherApps = view.context.getSystemService(LauncherApps::class.java) ?: return false
        return try {
            launcherApps.startShortcut(
                GOOGLE_APP_PACKAGE,
                GOOGLE_VOICE_SHORTCUT_ID,
                Utilities.getViewBounds(view),
                activity.getActivityLaunchOptions(view, item).toBundle(),
                Process.myUserHandle(),
            )
            true
        } catch (e: ActivityNotFoundException) {
            // The Google app no longer declares the shortcut, or it is disabled
            Log.w(TAG, "Voice search shortcut of the Google app not started", e)
            false
        } catch (e: IllegalStateException) {
            // The user is locked or the shortcuts are not available to the launcher
            Log.w(TAG, "Voice search shortcut of the Google app not started", e)
            false
        } catch (e: SecurityException) {
            // The launcher is not the default home app
            Log.w(TAG, "Voice search shortcut of the Google app not started", e)
            false
        }
    }

    private fun Intent.resolvedBy(context: Context): Intent? =
        takeIf {
            runCatching {
                    context.packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)
                }
                .getOrNull() != null
        }
}
