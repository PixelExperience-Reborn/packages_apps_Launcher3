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
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.launcher3.Flags.blurOnMoreSurfaces
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.dagger.ActivityContextSingleton
import com.android.launcher3.folder.Folder
import com.android.launcher3.graphics.PathWrapper
import com.android.launcher3.graphics.glass.BackdropBlur
import com.android.launcher3.graphics.glass.GlassBackdrop
import com.android.launcher3.graphics.glass.GlassDrawable
import com.android.launcher3.graphics.glass.GlassShape
import com.android.launcher3.graphics.glass.GlassSpec
import com.android.launcher3.graphics.glass.WindowBlur
import com.android.launcher3.util.WindowBlurState.WINDOW_BLUR_STATE
import com.android.launcher3.views.ActivityContext
import javax.inject.Inject
import javax.inject.Named
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Quickstep implementation of the helper class that creates and updates the blur drawable used
 * for folders and the homescreen popup.
 *
 * PixelExperience: it also gives the frosted glass of popups, folders and Recents when the
 * setting is on.
 */
@ActivityContextSingleton
class QuickstepBackgroundBlurHelper
@Inject
constructor(
    private val activityContext: ActivityContext,
    @Named(WINDOW_BLUR_STATE) private val blurState: ListenableRef<Boolean>,
) : BlurBackgroundHelper() {

    private val context = activityContext.asContext()
    private val prefs = LauncherPrefs.get(context)

    private val folderBlurRadius = context.resources.getDimension(R.dimen.folder_blur_radius)

    private val cornerRadius = Themes.getDialogCornerRadius(context)

    /** How glass looks; read once, as a theme change recreates the activity. */
    private val glassSpec: GlassSpec by lazy {
        val res = context.resources
        GlassSpec(
            blurRadius = res.getDimension(R.dimen.glass_blur_radius),
            tintAlpha = res.getInteger(R.integer.glass_tint_alpha),
            edgeColor = context.getColor(R.color.glass_edge),
            edgeWidth = res.getDimension(R.dimen.glass_edge_width),
        )
    }

    // The open folder: what lies behind it and the blurs drawn under its background.
    private var folderBackdrop: GlassBackdrop? = null
    private var folderBackdropBlur: BackdropBlur? = null
    private var folderBlurDrawable: BackgroundBlurDrawable? = null
    private val folderTransform = Matrix()
    private val folderArea = RectF()
    private val folderRadii = FloatArray(8)
    private val bounds = Rect()
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val edgeRect = RectF()

    override fun prepareToOpenFolder(folder: Folder) {
        if (!isBlurEnabled()) {
            return
        }

        val folderIcon = folder.folderIcon
        val folderNameVisibility: Int = folderIcon.folderName.visibility
        val isIconVisible = folderIcon.iconVisible

        folderIcon.setTextVisible(false)
        folderIcon.setIconVisible(false)

        // The folder is not in the drag layer yet, so it is not in the recording.
        folderBackdrop?.release()
        folderBackdrop = GlassBackdrop(activityContext.dragLayer, folder).also { it.record() }

        folderIcon.folderName.visibility = folderNameVisibility
        folderIcon.setIconVisible(isIconVisible)
    }

    override fun drawFolderBlur(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {
        // A picture of the folder taken in software can't hold render nodes.
        if (!isBlurEnabled() || !canvas.isHardwareAccelerated) {
            return
        }

        drawCrossWindowBlur(canvas, pathWrapper, view)
        drawWorkspaceBlur(canvas, pathWrapper, view)
    }

    /**
     * Blurs what lies behind the folder inside the window. It is aligned through every transform
     * of the folder, so it stays in place while the folder moves in from its icon.
     */
    private fun drawWorkspaceBlur(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {
        val backdrop = folderBackdrop ?: return
        if (!backdrop.hasContent) return
        if (!GlassDrawable.hostToAncestor(view, backdrop.container, folderTransform)) return
        val blur =
            folderBackdropBlur ?: BackdropBlur(folderRadius()).also { folderBackdropBlur = it }
        resolveFolderArea(pathWrapper, view)
        blur.draw(canvas, backdrop, folderTransform, folderArea, folderRadii, pathWrapper?.path)
    }

    private fun drawCrossWindowBlur(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {
        val d = folderBlurDrawable ?: createFolderBlurDrawable() ?: return

        d.setVisible(true, false)
        if (pathWrapper != null) {
            pathWrapper.bounds.roundOut(bounds)
            d.bounds = bounds
            d.setCornerRadius(pathWrapper.cornerRadius)
        } else {
            d.setBounds(0, 0, view.width, view.height)
            d.setCornerRadius(folderCornerRadius(view))
        }
        d.draw(canvas)
    }

    private fun createFolderBlurDrawable(): BackgroundBlurDrawable? =
        activityContext.dragLayer
            .getViewRootImpl()
            ?.createBackgroundBlurDrawable()
            ?.apply {
                setBlurRadius(folderRadius().toInt())
                setVisible(false, false)
            }
            ?.also { folderBlurDrawable = it }

    override fun drawFolderGlassEdge(canvas: Canvas, pathWrapper: PathWrapper?, view: View) {
        if (!isGlassEnabled() || glassSpec.edgeWidth <= 0f) return
        edgePaint.color = glassSpec.edgeColor
        if (pathWrapper != null) {
            // The canvas is clipped to the path: only the inner half of the stroke shows.
            edgePaint.strokeWidth = glassSpec.edgeWidth * 2
            canvas.drawPath(pathWrapper.path, edgePaint)
        } else {
            val inset = glassSpec.edgeWidth / 2f
            val radius = max(0f, folderCornerRadius(view) - inset)
            edgePaint.strokeWidth = glassSpec.edgeWidth
            edgeRect.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            edgeRect.inset(inset, inset)
            canvas.drawRoundRect(edgeRect, radius, radius, edgePaint)
        }
    }

    override fun getFolderBackgroundColor(opaqueColor: Int): Int =
        if (isGlassEnabled()) (opaqueColor and 0x00FFFFFF) or (glassSpec.tintAlpha shl 24)
        else opaqueColor

    private fun resolveFolderArea(pathWrapper: PathWrapper?, view: View) {
        if (pathWrapper != null) {
            folderArea.set(pathWrapper.bounds)
            folderRadii.fill(pathWrapper.cornerRadius)
        } else {
            folderArea.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            folderRadii.fill(folderCornerRadius(view))
        }
    }

    /** The corner radius of the open folder's background. */
    private fun folderCornerRadius(view: View): Float {
        val background = view.background as? GradientDrawable ?: return cornerRadius
        return if (background.cornerRadii == null) background.cornerRadius else cornerRadius
    }

    private fun folderRadius(): Float =
        if (isGlassEnabled()) glassSpec.blurRadius else folderBlurRadius

    override fun folderCloseComplete() {
        folderBackdrop?.release()
        folderBackdrop = null
        folderBackdropBlur?.release()
        folderBackdropBlur = null
        folderBlurDrawable?.setVisible(false, false)
        // The radius depends on the glass setting: make a new region for the next folder.
        folderBlurDrawable = null
    }

    override fun isBlurEnabled(): Boolean {
        return (blurOnMoreSurfaces() || isGlassOn()) && blurState.value
    }

    override fun isGlassEnabled(): Boolean = isGlassOn() && blurState.value

    private fun isGlassOn(): Boolean = prefs.get(LauncherPrefs.GLASS_SURFACES)

    override fun createGlassDrawable(
        host: View,
        baseColor: Int,
        shape: GlassShape,
        backdrop: GlassBackdrop?,
    ): GlassDrawable? {
        // Only the setting: a surface that lives on draws itself opaque while the window can't
        // blur, and glass again once it can.
        if (!isGlassOn()) return null
        return GlassDrawable(
            host,
            glassSpec,
            baseColor,
            shape,
            backdrop,
            windowBlurFactory = ::createWindowBlur,
            canBlur = { blurState.value },
        )
    }

    private fun createWindowBlur(host: View): WindowBlur? {
        val drawable = host.getViewRootImpl()?.createBackgroundBlurDrawable() ?: return null
        drawable.setBlurRadius(glassSpec.blurRadius.roundToInt())
        return SurfaceFlingerBlur(drawable)
    }

    /** A blur region that SurfaceFlinger draws behind the window. */
    private class SurfaceFlingerBlur(private val drawable: BackgroundBlurDrawable) : WindowBlur {

        override fun update(bounds: Rect, radii: FloatArray, alpha: Int) {
            // Visibility and opacity first: the hole is only built while the region shows.
            drawable.setVisible(true, false)
            drawable.alpha = alpha
            drawable.setCornerRadius(
                radii[0],
                radii[1],
                radii[2],
                radii[3],
                radii[6],
                radii[7],
                radii[4],
                radii[5],
            )
            drawable.bounds = bounds
        }

        override fun draw(canvas: Canvas) = drawable.draw(canvas)

        override fun release() {
            drawable.setVisible(false, false)
        }
    }
}
