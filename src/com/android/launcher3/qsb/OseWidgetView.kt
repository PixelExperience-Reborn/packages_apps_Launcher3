/*
 * Copyright (C) 2025 The Android Open Source Project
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

import android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.RemoteViews
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.popup.PopupContainer
import com.android.launcher3.util.RunnableList
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.ViewEx.registerLifecycleTask
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.LauncherAppWidgetHostView

/**
 * Renders the On-device search engine's widget [RemoteViews] based on [AppWidgetProviderInfo] by
 * listening to OSE changes through [OseWidgetManager]
 *
 * PixelExperience-Reborn: shows the search bar drawn by the launcher in place of the
 * [RemoteViews] of the widget.
 */
class OseWidgetView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    LauncherAppWidgetHostView(context) {

    private val oseWidgetManager = context.appComponent.oseWidgetManager
    @VisibleForTesting var closeActions = RunnableList()
    private val activityContext: ActivityContext = ActivityContext.lookupContext(context)

    internal var autoUpdateTag = true

    // PixelExperience-Reborn: the launcher draws the search bar itself (layout/qsb_bar), laid out
    // as the Pixel search bar, instead of the widget of the search engine, which ignores the
    // monoThemeEnabled option on this launcher. The themed search bar setting draws its icons in
    // tones of the system palette; off, the Google "G" has its own colors and the other icons the
    // color of the text, black in the light theme and white in the dark one.
    private val prefs = LauncherPrefs.get(context)
    private var bar: View? = null

    private fun applyViews() {
        val bar = bar?.takeIf { it.parent === this }
        if (bar == null) {
            // A broken RemoteViews makes the host show getErrorView, which is the search bar
            updateAppWidget(RemoteViews(context.packageName, 0))
        } else {
            bindBar(bar)
        }
    }

    init {
        activityContext.appWidgetHolder?.onViewCreationCallback?.accept(this)
        setOnLongClickListener {
            PopupContainer.showForMenuItems(
                activityContext,
                this,
                activityContext.activityComponent.getOseWidgetOptionsProvider().getOptionItems(),
            ) != null
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachedToWindow()
    }

    @VisibleForTesting
    fun attachedToWindow() {
        closeActions.executeAllAndClear()

        // We use INVALID_APPWIDGET_ID because appWidgetId is not tracked in OseWidgetView. Instead
        // it is managed by OseWidgetManager and QsbAppWidgetHost.
        closeActions.add(
            oseWidgetManager.providerInfo.forEach(activityContext.uiExecutor) {
                setAppWidget(INVALID_APPWIDGET_ID, it)
                // The search engine may have changed: bind the search bar to the current one
                applyViews()
                if (autoUpdateTag) tag = getTagInfo(it)
                Log.i(TAG, "setAppWidget providerInfo=$it")
            }::close
        )
        val themeListener = LauncherPrefChangeListener { key ->
            if (key == LauncherPrefs.QSB_MONET_ENABLED.sharedPrefKey) post { applyViews() }
        }
        prefs.addListener(themeListener, LauncherPrefs.QSB_MONET_ENABLED)
        closeActions.add { prefs.removeListener(themeListener, LauncherPrefs.QSB_MONET_ENABLED) }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        detachedFromWindow()
    }

    @VisibleForTesting
    fun detachedFromWindow() {
        closeActions.executeAllAndClear()
    }

    override fun shouldDelayChildPressedState(): Boolean {
        // Delay the ripple effect on the widget view when swiping up from home screen
        // to go to all apps.
        return true
    }

    override fun getErrorView(): View {
        val bar = View.inflate(context, R.layout.qsb_bar, null)
        this.bar = bar
        bindBar(bar)
        // Installing, updating or removing apps changes what the buttons can open
        val appsStore = activityContext.activityComponent.appsStore
        val updateListener = AllAppsStore.OnUpdateListener { bindBar(bar) }
        bar.registerLifecycleTask {
            appsStore.addUpdateListener(updateListener)
            SafeCloseable { appsStore.removeUpdateListener(updateListener) }
        }
        return bar
    }

    /**
     * Binds the search bar to the search engine: the Google "G", or the search icon for any other
     * engine, then voice search, visual search and AI Mode, each one shown only when it opens
     * something: AI Mode and visual search only with the Google app, voice search with any engine
     * that handles it. Tapping the bar opens the global search of the engine, a long press the
     * search bar menu.
     */
    private fun bindBar(bar: View) {
        val pkg = QsbActions.searchPackage(context)
        val isGoogle = QsbActions.isGoogle(pkg)
        val themed = prefs.get(LauncherPrefs.QSB_MONET_ENABLED)
        val textColor = ColorStateList.valueOf(context.getColor(R.color.qsb_bar_icon))
        // The icons are drawn in tones of the system palette; a tint makes them of one color
        val iconTint = if (themed) null else textColor
        val search = Intent(GLOBAL_SEARCH_ACTION).apply { pkg?.let { setPackage(it) } }
        for (id in intArrayOf(R.id.qsb_bar, R.id.qsb_bar_field)) {
            bar.findViewById<View>(id).apply {
                setOnClickIntent(search)
                setOnLongClickListener { this@OseWidgetView.performLongClick() }
            }
        }
        bar.findViewById<ImageView>(R.id.qsb_bar_logo).apply {
            when {
                !isGoogle -> setImageResource(R.drawable.ic_allapps_search)
                themed -> setImageResource(R.drawable.ic_qsb_bar_google_g)
                else -> setImageResource(R.drawable.ic_qsb_google_g)
            }
            imageTintList = if (isGoogle) null else textColor
        }
        bar.findViewById<ImageView>(R.id.qsb_bar_mic)
            .bindStart(QsbActions.voiceSearchIntent(context, pkg), iconTint)
        bar.findViewById<ImageView>(R.id.qsb_bar_lens)
            .bindStart(if (isGoogle) QsbActions.lensIntent(context) else null, iconTint)
        bar.findViewById<ImageView>(R.id.qsb_bar_ai_mode)
            .bindStart(if (isGoogle) QsbActions.aiModeIntent(context) else null, iconTint)
    }

    private fun ImageView.bindStart(intent: Intent?, tint: ColorStateList?) {
        if (intent == null) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        imageTintList = tint
        setOnClickListener {
            activityContext.startActivitySafely(
                this@OseWidgetView,
                QsbActions.launchIntent(intent),
                this@OseWidgetView.tag as? ItemInfo,
            )
        }
        setOnLongClickListener { this@OseWidgetView.performLongClick() }
    }

    fun View.setOnClickIntent(intent: Intent) = setOnClickListener {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (intent.action == Intent.ACTION_VIEW) {
            // Browser Intent and set the default browser package.
            val resolveInfo =
                runCatching {
                        context.packageManager.resolveActivity(
                            intent,
                            PackageManager.MATCH_DEFAULT_ONLY,
                        )
                    }
                    .getOrNull()
            resolveInfo?.activityInfo?.packageName.apply { intent.setPackage(this) }
        }
        activityContext.startActivitySafely(
            this@OseWidgetView,
            intent,
            this@OseWidgetView.tag as? ItemInfo,
        )
    }

    private class QsbItemInfo : ItemInfo() {

        override fun getStableId() = STABLE_ID
    }

    companion object {
        private const val TAG = "OseWidgetView"
        private const val GLOBAL_SEARCH_ACTION = "android.search.action.GLOBAL_SEARCH"

        private val STABLE_ID = Object()

        private fun getTagInfo(provider: AppWidgetProviderInfo?): ItemInfo {
            val info =
                provider?.let { LauncherAppWidgetInfo(INVALID_APPWIDGET_ID, it.provider) }
                    ?: QsbItemInfo()
            info.id = R.id.search_container_hotseat
            info.container = Favorites.CONTAINER_HOTSEAT
            return info
        }
    }
}
