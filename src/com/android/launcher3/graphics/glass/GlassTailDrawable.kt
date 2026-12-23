/*
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.graphics.glass

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.ColorInt
import com.android.launcher3.graphics.glass.GlassDrawable.Companion.hostAlpha
import com.android.launcher3.graphics.glass.GlassDrawable.Companion.hostToAncestor
import com.android.launcher3.graphics.glass.GlassDrawable.Companion.withAlpha
import kotlin.math.max

/**
 * Frosted glass of the tail of a glass popup (the arrow that points at what the popup is for), in
 * the four layers of [GlassDrawable], so that the tail and the [body] it grows out of read as one
 * surface:
 * - the compositor's blur of what lies behind the window. It can only blur rectangles, so the tail
 *   is covered by one rectangle per run of pixel rows; they all show the same blurred image as the
 *   body, so no seam shows between them,
 * - the blur of what lies behind the tail inside the window ([backdrop]), clipped to the tail,
 * - a translucent coat of the surface colour,
 * - the fine light edge, along the sides and the tip only: it meets the edge of the body, which
 *   leaves its own open where the tail joins it (see [GlassDrawable.setEdgeJoin]).
 *
 * The tail is [tail] (in the coordinates of the host) less the body, so the two coats never lie on
 * each other. Like [GlassDrawable] it follows the opacity of its host before every frame and is
 * drawn opaque while the window can't blur or on a software canvas.
 */
class GlassTailDrawable(
    private val host: View,
    private val spec: GlassSpec,
    @ColorInt baseColor: Int,
    tail: Path,
    private val body: GlassNeighbour,
    private val backdrop: GlassBackdrop?,
    private val windowBlurFactory: (View) -> WindowBlur?,
    private val canBlur: () -> Boolean,
) : Drawable(), View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {

    private val tintColor = withAlpha(baseColor, spec.tintAlpha)
    private val opaqueColor = withAlpha(baseColor, 255)
    private val hasEdge = spec.edgeWidth > 0f && (spec.edgeColor ushr 24) > 0

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = spec.edgeWidth * 2f
        }

    private val tailPath = Path(tail)
    private val bodyPath = Path()
    private val areaPath = Path()
    private val joinedPath = Path()
    private val checkPath = Path()
    private val areaBounds = RectF()
    private val drawnBodyBounds = RectF()
    private val checkBodyBounds = RectF()
    private val noRadii = FloatArray(8)

    // The compositor's blur, one rectangle per run of pixel rows of the tail.
    private val region = Region()
    private val regionClip = Region()
    private val strips = ArrayList<Rect>()
    private val stripBounds = Rect()
    private var stripsValid = false
    private val windowBlurs = ArrayList<WindowBlur>()
    private var blurAlpha = -1

    private val backdropBlur = backdrop?.let { BackdropBlur(spec.blurRadius) }
    private val drawnTransform = Matrix()
    private val checkTransform = Matrix()

    private var drawnWithBlur = false
    private var drawableAlpha = 255
    private var observer: ViewTreeObserver? = null
    private var disposed = false

    init {
        host.addOnAttachStateChangeListener(this)
        if (host.isAttachedToWindow) onViewAttachedToWindow(host)
    }

    override fun draw(canvas: Canvas) {
        if (disposed || !resolveArea()) return

        if (!canvas.isHardwareAccelerated || !canBlur()) {
            // As the body: opaque in a picture of the view, or while the window can't blur.
            if (canvas.isHardwareAccelerated) {
                releaseWindowBlurs()
                drawnWithBlur = false
            }
            fillPaint.color = modulate(opaqueColor)
            canvas.drawPath(areaPath, fillPaint)
            return
        }
        drawnWithBlur = true

        // What lies behind the window, through holes that together cover the tail.
        updateWindowBlurs(max(1, hostAlpha(host, drawableAlpha)))
        for (blur in windowBlurs) blur.draw(canvas)

        // What lies behind the tail inside the window.
        if (backdrop != null && backdropBlur != null) {
            if (hostToAncestor(host, backdrop.container, drawnTransform)) {
                backdropBlur.draw(canvas, backdrop, drawnTransform, areaBounds, noRadii, areaPath)
            }
        }

        fillPaint.color = modulate(tintColor)
        canvas.drawPath(areaPath, fillPaint)

        if (hasEdge) {
            // The inner half of a stroke along the outline of the tail and the body together, in
            // the part that lies on the tail: its sides and tip, running on into the body's edge.
            joinedPath.set(tailPath)
            if (!bodyPath.isEmpty) joinedPath.op(bodyPath, Path.Op.UNION)
            val save = canvas.save()
            canvas.clipPath(areaPath)
            edgePaint.color = modulate(spec.edgeColor)
            canvas.drawPath(joinedPath, edgePaint)
            canvas.restoreToCount(save)
        }
    }

    /** Works out the tail less the body. Returns false when nothing of it is left. */
    private fun resolveArea(): Boolean {
        bodyPath.rewind()
        if (body.resolve(bodyPath) && !bodyPath.isEmpty) {
            bodyPath.computeBounds(checkBodyBounds, true)
        } else {
            bodyPath.rewind()
            checkBodyBounds.setEmpty()
        }
        if (checkBodyBounds != drawnBodyBounds) {
            drawnBodyBounds.set(checkBodyBounds)
            stripsValid = false
        }
        areaPath.set(tailPath)
        if (!bodyPath.isEmpty) areaPath.op(bodyPath, Path.Op.DIFFERENCE)
        if (areaPath.isEmpty) {
            releaseWindowBlurs()
            return false
        }
        areaPath.computeBounds(areaBounds, true)
        return true
    }

    private fun updateWindowBlurs(alpha: Int) {
        if (!stripsValid || stripBounds != bounds) {
            stripBounds.set(bounds)
            strips.clear()
            regionClip.set(bounds)
            if (region.setPath(areaPath, regionClip)) {
                val iterator = RegionIterator(region)
                var rect = Rect()
                while (iterator.next(rect)) {
                    strips.add(rect)
                    rect = Rect()
                }
            }
            stripsValid = true
            while (windowBlurs.size > strips.size) windowBlurs
                .removeAt(windowBlurs.size - 1)
                .release()
        }
        while (windowBlurs.size < strips.size) {
            windowBlurs.add(windowBlurFactory(host) ?: break)
        }
        for (i in windowBlurs.indices) windowBlurs[i].update(strips[i], noRadii, alpha)
        blurAlpha = alpha
    }

    override fun onPreDraw(): Boolean {
        if (disposed || !isVisible) return true
        if (backdrop != null && backdrop.autoRefresh && backdrop.isStale()) {
            if (backdrop.record()) {
                invalidateSelf()
                return true
            }
        }
        if (drawnWithBlur != canBlur()) {
            // Blur turned on or off for the window: switch between glass and opaque.
            invalidateSelf()
            return true
        }
        if (!drawnWithBlur) return true
        checkPath.rewind()
        if (!body.resolve(checkPath) || checkPath.isEmpty) {
            checkBodyBounds.setEmpty()
        } else {
            checkPath.computeBounds(checkBodyBounds, true)
        }
        if (checkBodyBounds != drawnBodyBounds) {
            // The body moved: cut the tail out of it again.
            invalidateSelf()
            return true
        }
        if (
            backdrop != null &&
                hostToAncestor(host, backdrop.container, checkTransform) &&
                checkTransform != drawnTransform
        ) {
            // The tail moved over what lies behind it: realign the blurred content.
            invalidateSelf()
        }
        val alpha = hostAlpha(host, drawableAlpha)
        if (alpha != blurAlpha && windowBlurs.isNotEmpty()) {
            for (i in windowBlurs.indices) windowBlurs[i].update(strips[i], noRadii, alpha)
            blurAlpha = alpha
        }
        return true
    }

    private fun modulate(color: Int): Int =
        if (drawableAlpha == 255) color else withAlpha(color, (color ushr 24) * drawableAlpha / 255)

    private fun releaseWindowBlurs() {
        windowBlurs.forEach { it.release() }
        windowBlurs.clear()
        blurAlpha = -1
    }

    /** Stops following the host: call when the drawable is taken off it. */
    fun dispose() {
        if (disposed) return
        disposed = true
        host.removeOnAttachStateChangeListener(this)
        removeObserver()
        releaseWindowBlurs()
        backdropBlur?.release()
    }

    override fun onViewAttachedToWindow(v: View) {
        if (disposed) return
        removeObserver()
        observer = v.viewTreeObserver.also { it.addOnPreDrawListener(this) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        removeObserver()
        // The regions belong to the window the host left: new ones are made on the next draw.
        releaseWindowBlurs()
        backdropBlur?.release()
        drawnWithBlur = false
    }

    private fun removeObserver() {
        observer?.let { if (it.isAlive) it.removeOnPreDrawListener(this) }
        observer = null
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) releaseWindowBlurs() else if (changed) invalidateSelf()
        return changed
    }

    override fun setAlpha(alpha: Int) {
        if (drawableAlpha != alpha) {
            drawableAlpha = alpha
            invalidateSelf()
        }
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        outline.setPath(tailPath)
        // A glass surface casts no shadow: it would show through.
        outline.alpha = 0f
    }
}
