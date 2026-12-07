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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent

/**
 * The actions of the Pixel style search bars of the home screen and of all apps.
 *
 * Every action is returned only when an installed app handles it, so a search bar shows only the
 * buttons that open something.
 */
object QsbActions {

    const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    private const val VOICE_SEARCH_ACTION = "android.speech.action.WEB_SEARCH"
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

    private fun Intent.resolvedBy(context: Context): Intent? =
        takeIf {
            runCatching {
                    context.packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)
                }
                .getOrNull() != null
        }
}
