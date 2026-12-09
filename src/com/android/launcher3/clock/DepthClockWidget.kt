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

package com.android.launcher3.clock

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.view.View
import com.android.launcher3.R
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo.CUSTOM_WIDGET_PACKAGE
import com.android.launcher3.widget.custom.CustomWidget

/**
 * The live clock of the home screen: the time in deep white digits over the colors of the
 * wallpaper, with a neon robot living behind the digits.
 *
 * It is drawn by the launcher itself, so it is not offered in the widget picker. The clock is
 * pinned: it always lies at the top of the first page across the whole width of the grid, it can
 * not be moved or removed, only made one or two rows high (see [DepthClockPlacement]). It is
 * shown unless it is turned off in the settings of the home screen.
 */
object DepthClockWidget : CustomWidget {

    override val id: String = "pe-depth-clock"

    /** Height of the clock in rows: a new clock is one row high and can be made two rows high */
    const val DEFAULT_SPAN_Y = 1
    const val MIN_SPAN_Y = 1
    const val MAX_SPAN_Y = 2

    @JvmField val COMPONENT = ComponentName(CUSTOM_WIDGET_PACKAGE, id)

    override fun updateWidgetInfo(context: Context, info: LauncherAppWidgetProviderInfo) {
        // The info is a copy of the first installed widget: nothing of that widget may remain
        info.label = context.getString(R.string.depth_clock_label)
        info.configure = null
        info.icon = 0
        info.previewImage = 0
        info.previewLayout = 0
        info.initialLayout = 0
        info.initialKeyguardLayout = 0
        info.autoAdvanceViewId = View.NO_ID
        info.updatePeriodMillis = 0
        info.descriptionRes = 0
        info.minWidth = 0
        info.minHeight = 0
        info.minResizeWidth = 0
        info.minResizeHeight = 0
        info.maxResizeWidth = 0
        info.maxResizeHeight = 0
        info.targetCellWidth = 0
        info.targetCellHeight = 0
        info.widgetCategory = AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
        info.widgetFeatures = AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER

        // Always as wide as the grid: only the height can change
        info.resizeMode = AppWidgetProviderInfo.RESIZE_VERTICAL
        info.spanX = context.appComponent.idp.numColumns
        info.minSpanX = 1
        info.maxSpanX = Int.MAX_VALUE
        info.spanY = DEFAULT_SPAN_Y
        info.minSpanY = MIN_SPAN_Y
        info.maxSpanY = MAX_SPAN_Y
    }

    override fun createView(context: Context, info: LauncherAppWidgetProviderInfo): AppWidgetHostView =
        DepthClockHostView(context, info)

    /** Whether the [item] is the clock */
    @JvmStatic
    fun isClock(item: ItemInfo?): Boolean =
        item is LauncherAppWidgetInfo && COMPONENT == item.providerName
}
