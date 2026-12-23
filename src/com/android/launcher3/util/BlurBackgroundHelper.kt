/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.launcher3.util

import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import androidx.annotation.ColorInt
import com.android.launcher3.dagger.ActivityContextSingleton
import com.android.launcher3.folder.Folder
import com.android.launcher3.graphics.PathWrapper
import com.android.launcher3.graphics.glass.GlassBackdrop
import com.android.launcher3.graphics.glass.GlassDrawable
import com.android.launcher3.graphics.glass.GlassNeighbour
import com.android.launcher3.graphics.glass.GlassShape
import com.android.launcher3.graphics.glass.GlassTailDrawable
import javax.inject.Inject

/**
 * Helper class that creates and updates the blur drawable used for folders and the homescreen
 * popup.
 */
@ActivityContextSingleton
open class BlurBackgroundHelper @Inject constructor() {

    open fun prepareToOpenFolder(folder: Folder) {}

    open fun drawFolderBlur(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {}

    open fun folderCloseComplete() {}

    open fun isBlurEnabled() = false

    /**
     * Whether popups, folders and Recents are drawn as frosted glass: the setting is on and the
     * window can blur what lies behind it.
     */
    open fun isGlassEnabled() = false

    /**
     * A frosted glass background for [host] in the colour [baseColor], over the [shape] of the
     * drawable, that blurs [backdrop] for what lies behind it inside the window. Null when the
     * setting is off; while the window can't blur, the drawable is opaque.
     */
    open fun createGlassDrawable(
        host: View,
        @ColorInt baseColor: Int,
        shape: GlassShape,
        backdrop: GlassBackdrop?,
    ): GlassDrawable? = null

    /**
     * A frosted glass background for [host], the tail of a glass popup: [tail] (in the coordinates
     * of the host) less the popup's [body], in the colour [baseColor], blurring [backdrop] like the
     * body. Null when the setting is off; while the window can't blur, the drawable is opaque.
     */
    open fun createGlassTailDrawable(
        host: View,
        @ColorInt baseColor: Int,
        tail: Path,
        body: GlassNeighbour,
        backdrop: GlassBackdrop?,
    ): GlassTailDrawable? = null

    /** Draws the light edge of an open folder's glass over its [pathWrapper] or bounds. */
    open fun drawFolderGlassEdge(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {}

    /** The colour of an open folder's background: translucent when it is glass. */
    @ColorInt open fun getFolderBackgroundColor(@ColorInt opaqueColor: Int): Int = opaqueColor
}
