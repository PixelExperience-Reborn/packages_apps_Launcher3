/*
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.graphics.glass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import androidx.annotation.ColorInt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How a glass surface looks: the same for every surface of an activity. */
class GlassSpec(
    /** Blur radius in pixels, for both what lies behind the window and inside it. */
    val blurRadius: Float,
    /** Opacity (0-255) of the surface colour laid over the blur. */
    val tintAlpha: Int,
    /** Colour of the fine edge that catches the light. */
    @ColorInt val edgeColor: Int,
    /** Width of that edge in pixels, 0 for none. */
    val edgeWidth: Float,
)

/**
 * The blur that the compositor draws behind the launcher window, for one glass surface. It is given
 * by the activity, as only it can reach the window.
 */
interface WindowBlur {
    /**
     * Places the blurred region over [bounds] of the host view, with corner radii in pixels on
     * screen ([radii] in [Path.addRoundRect] order) and opacity [alpha] (0-255).
     */
    fun update(bounds: Rect, radii: FloatArray, alpha: Int)

    /** Draws the hole through which the blurred region shows, in the coordinates of the host. */
    fun draw(canvas: Canvas)

    /** Removes the region. */
    fun release()
}

/** The area of a glass surface. */
fun interface GlassShape {
    /**
     * Puts the area of a glass drawable with [bounds] into [outRect] and its corner radii, in
     * [Path.addRoundRect] order, into [outRadii]. Returns false when there is nothing to draw.
     */
    fun resolve(bounds: Rect, outRect: RectF, outRadii: FloatArray): Boolean

    companion object {
        /** The bounds of the drawable with the given corner [radii]. */
        @JvmStatic
        fun fixed(radii: FloatArray): GlassShape {
            val copy = radii.copyOf(8)
            return GlassShape { bounds, outRect, outRadii ->
                outRect.set(bounds)
                copy.copyInto(outRadii)
                true
            }
        }

        /** The bounds of the drawable with one corner [radius]. */
        @JvmStatic fun uniform(radius: Float): GlassShape = fixed(FloatArray(8) { radius })

        /**
         * The rounded rectangle that [provider] gives as the outline of [host]: for views that clip
         * their background to an animated outline.
         */
        @JvmStatic
        fun outline(host: View, provider: () -> ViewOutlineProvider?): GlassShape {
            val outline = Outline()
            val rect = Rect()
            return GlassShape { _, outRect, outRadii ->
                val source = provider() ?: return@GlassShape false
                outline.setEmpty()
                source.getOutline(host, outline)
                if (!outline.getRect(rect) || rect.isEmpty) return@GlassShape false
                outRect.set(rect)
                outRadii.fill(max(0f, outline.radius))
                true
            }
        }
    }
}

/** The area of a glass surface next to another one, such as the body and the tail of a popup. */
fun interface GlassNeighbour {
    /**
     * Adds the area, in the coordinates of the host of the other surface, to [out]. Returns false
     * when there is none now.
     */
    fun resolve(out: Path): Boolean
}

/**
 * Frosted glass background of a launcher surface, drawn in four layers:
 * - the compositor's blur of what lies behind the launcher window (wallpaper, the live app),
 * - the blur of what lies behind the surface inside the window ([backdrop]: icons, widgets, task
 *   snapshots), aligned to the screen through every transform of the host,
 * - a translucent coat of the surface colour,
 * - a fine light edge.
 *
 * The compositor's blur can only be a rounded rectangle and does not follow the opacity of the
 * views, so the drawable follows the opacity, scale and outline of its host before every frame.
 * When the window can't blur (battery saver, or blur turned off for the device) the surface is
 * drawn opaque, so it stays readable; so is it in a picture of the view taken in software.
 */
class GlassDrawable(
    private val host: View,
    private val spec: GlassSpec,
    @ColorInt baseColor: Int,
    private val shape: GlassShape,
    private val backdrop: GlassBackdrop?,
    private val windowBlurFactory: (View) -> WindowBlur?,
    private val canBlur: () -> Boolean,
) : Drawable(), View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {

    private val tintColor = withAlpha(baseColor, spec.tintAlpha)
    private val opaqueColor = withAlpha(baseColor, 255)

    /** The colour of the surface, opaque: a surface that joins this one takes it too. */
    @get:ColorInt
    val surfaceColor: Int
        get() = opaqueColor

    private val hasEdge = spec.edgeWidth > 0f && Color.alpha(spec.edgeColor) > 0

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = spec.edgeWidth
        }
    private val path = Path()
    private val edgePath = Path()
    private val outlinePath = Path()

    // The shape drawn last, and the one checked before a frame.
    private val drawnRect = RectF()
    private val drawnRadii = FloatArray(8)
    private val checkRect = RectF()
    private val checkRadii = FloatArray(8)
    private val edgeRect = RectF()
    private val edgeRadii = FloatArray(8)

    // A surface that joins this one, such as the tail of a popup: the edge runs around both.
    private var edgeJoin: GlassNeighbour? = null
    private val joinPath = Path()
    private val joinedPath = Path()
    private val drawnJoinBounds = RectF()
    private val checkJoinBounds = RectF()

    private val backdropBlur = backdrop?.let { BackdropBlur(spec.blurRadius) }
    private val drawnTransform = Matrix()
    private val checkTransform = Matrix()

    private var windowBlur: WindowBlur? = null
    private val blurBounds = Rect()
    private val blurRadii = FloatArray(8)
    private var blurAlpha = -1
    private var blurScale = 1f

    private var drawnWithBlur = false
    private var drawableAlpha = 255
    private var observer: ViewTreeObserver? = null
    private var disposed = false

    init {
        host.addOnAttachStateChangeListener(this)
        if (host.isAttachedToWindow) onViewAttachedToWindow(host)
    }

    override fun draw(canvas: Canvas) {
        if (disposed || !shape.resolve(bounds, drawnRect, drawnRadii) || drawnRect.isEmpty) return
        path.rewind()
        path.addRoundRect(drawnRect, drawnRadii, Path.Direction.CW)

        if (!canvas.isHardwareAccelerated) {
            // A picture of the view (software canvas) can't hold render nodes: draw it opaque.
            fillPaint.color = modulate(opaqueColor)
            canvas.drawPath(path, fillPaint)
            return
        }
        if (!canBlur()) {
            releaseWindowBlur()
            drawnWithBlur = false
            fillPaint.color = modulate(opaqueColor)
            canvas.drawPath(path, fillPaint)
            return
        }
        drawnWithBlur = true

        // What lies behind the window. The hole is recorded even while the host is still
        // transparent: the opacity of the region itself follows the host before every frame.
        val blur = windowBlur ?: windowBlurFactory(host)?.also { windowBlur = it }
        if (blur != null) {
            blurScale = hostScale()
            updateWindowBlur(blur, max(1, effectiveAlpha()))
            blur.draw(canvas)
        }

        // What lies behind the surface inside the window.
        if (backdrop != null && backdropBlur != null) {
            if (hostToAncestor(host, backdrop.container, drawnTransform)) {
                backdropBlur.draw(canvas, backdrop, drawnTransform, drawnRect, drawnRadii)
            }
        }

        fillPaint.color = modulate(tintColor)
        canvas.drawPath(path, fillPaint)

        drawnJoinBounds.setEmpty()
        if (hasEdge) {
            edgePaint.color = modulate(spec.edgeColor)
            if (resolveJoin(joinPath, drawnJoinBounds)) {
                // One edge around this surface and the one that joins it: the inner half of a
                // stroke along the outline of both, in the part that lies on this surface.
                joinedPath.set(path)
                joinedPath.op(joinPath, Path.Op.UNION)
                val save = canvas.save()
                canvas.clipPath(path)
                edgePaint.strokeWidth = spec.edgeWidth * 2f
                canvas.drawPath(joinedPath, edgePaint)
                edgePaint.strokeWidth = spec.edgeWidth
                canvas.restoreToCount(save)
            } else {
                val inset = spec.edgeWidth / 2f
                edgeRect.set(drawnRect)
                edgeRect.inset(inset, inset)
                for (i in 0 until 8) edgeRadii[i] = max(0f, drawnRadii[i] - inset)
                edgePath.rewind()
                edgePath.addRoundRect(edgeRect, edgeRadii, Path.Direction.CW)
                canvas.drawPath(edgePath, edgePaint)
            }
        }
    }

    /**
     * Leaves the edge open where another glass surface joins this one, such as the tail of a popup,
     * so that one edge runs around both. [join] gives the area of that surface in the coordinates
     * of the host; null for none.
     */
    fun setEdgeJoin(join: GlassNeighbour?) {
        if (edgeJoin !== join) {
            edgeJoin = join
            invalidateSelf()
        }
    }

    /** Puts the area of the joining surface into [out] and its bounds into [outBounds]. */
    private fun resolveJoin(out: Path, outBounds: RectF): Boolean {
        out.rewind()
        val join = edgeJoin ?: return false
        if (!join.resolve(out) || out.isEmpty) return false
        out.computeBounds(outBounds, true)
        return true
    }

    /** Puts the area of this drawable and its corner radii into [outRect] and [outRadii]. */
    fun resolveShape(outRect: RectF, outRadii: FloatArray): Boolean =
        shape.resolve(bounds, outRect, outRadii)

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
        if (
            shape.resolve(bounds, checkRect, checkRadii) &&
                (checkRect != drawnRect || !checkRadii.contentEquals(drawnRadii))
        ) {
            // The outline moved (reveal or expand animation): redraw every layer with it.
            invalidateSelf()
            return true
        }
        if (hasEdge && (edgeJoin != null || !drawnJoinBounds.isEmpty)) {
            if (!resolveJoin(joinPath, checkJoinBounds)) checkJoinBounds.setEmpty()
            if (checkJoinBounds != drawnJoinBounds) {
                // The joining surface moved, came or went: open or close the edge with it.
                invalidateSelf()
                return true
            }
        }
        if (
            backdrop != null &&
                hostToAncestor(host, backdrop.container, checkTransform) &&
                checkTransform != drawnTransform
        ) {
            // The host moved over what lies behind it: realign the blurred content.
            invalidateSelf()
        }
        val blur = windowBlur ?: return true
        val alpha = effectiveAlpha()
        val scale = hostScale()
        if (alpha != blurAlpha || scale != blurScale) {
            blurScale = scale
            updateWindowBlur(blur, alpha)
        }
        return true
    }

    private fun updateWindowBlur(blur: WindowBlur, alpha: Int) {
        blurBounds.set(
            floor(drawnRect.left).toInt(),
            floor(drawnRect.top).toInt(),
            ceil(drawnRect.right).toInt(),
            ceil(drawnRect.bottom).toInt(),
        )
        for (i in 0 until 8) blurRadii[i] = drawnRadii[i] * blurScale
        blur.update(blurBounds, blurRadii, alpha)
        blurAlpha = alpha
    }

    /** Opacity of the host on screen, with every parent's and this drawable's own. */
    private fun effectiveAlpha(): Int = hostAlpha(host, drawableAlpha)

    /** How much the host is scaled on screen. */
    private fun hostScale(): Float {
        var scale = 1f
        var view: View? = host
        while (view != null) {
            scale *= sqrt(abs(view.scaleX * view.scaleY))
            view = view.parent as? View
        }
        return scale
    }

    private fun modulate(color: Int): Int =
        if (drawableAlpha == 255) color
        else withAlpha(color, Color.alpha(color) * drawableAlpha / 255)

    private fun releaseWindowBlur() {
        windowBlur?.release()
        windowBlur = null
        blurAlpha = -1
    }

    /** Stops following the host: call when the drawable is taken off it. */
    fun dispose() {
        if (disposed) return
        disposed = true
        host.removeOnAttachStateChangeListener(this)
        removeObserver()
        releaseWindowBlur()
        backdropBlur?.release()
    }

    override fun onViewAttachedToWindow(v: View) {
        if (disposed) return
        removeObserver()
        observer = v.viewTreeObserver.also { it.addOnPreDrawListener(this) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        removeObserver()
        // The region belongs to the window the host left: a new one is made on the next draw.
        releaseWindowBlur()
        backdropBlur?.release()
        drawnWithBlur = false
    }

    private fun removeObserver() {
        observer?.let { if (it.isAlive) it.removeOnPreDrawListener(this) }
        observer = null
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) releaseWindowBlur() else if (changed) invalidateSelf()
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
        if (shape.resolve(bounds, checkRect, checkRadii) && !checkRect.isEmpty) {
            val radius = checkRadii[0]
            if (checkRadii.all { it == radius }) {
                outline.setRoundRect(
                    checkRect.left.roundToInt(),
                    checkRect.top.roundToInt(),
                    checkRect.right.roundToInt(),
                    checkRect.bottom.roundToInt(),
                    radius,
                )
            } else {
                outlinePath.rewind()
                outlinePath.addRoundRect(checkRect, checkRadii, Path.Direction.CW)
                outline.setPath(outlinePath)
            }
            // A glass surface casts no shadow: it would show through.
            outline.alpha = 0f
        } else {
            super.getOutline(outline)
        }
    }

    companion object {
        /** [color] with the opacity [alpha] (0-255). */
        @JvmStatic
        fun withAlpha(color: Int, alpha: Int): Int =
            (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

        /**
         * Opacity (0-255) of [host] on screen: [drawableAlpha] with the opacity of the host and of
         * every parent, or 0 when one of them is not visible.
         */
        @JvmStatic
        fun hostAlpha(host: View, drawableAlpha: Int): Int {
            var alpha = drawableAlpha / 255f
            var view: View? = host
            while (view != null) {
                if (view.visibility != View.VISIBLE) return 0
                alpha *= view.alpha * view.transitionAlpha
                view = view.parent as? View
            }
            return (alpha * 255f).roundToInt().coerceIn(0, 255)
        }

        /**
         * Puts the transform from the coordinates of [view] to those of its [ancestor] into [out].
         * Returns false when [ancestor] does not hold [view].
         */
        @JvmStatic
        fun hostToAncestor(view: View, ancestor: View, out: Matrix): Boolean {
            out.reset()
            var current = view
            while (current !== ancestor) {
                val matrix = current.matrix
                if (!matrix.isIdentity) out.postConcat(matrix)
                val parent = current.parent as? View ?: return false
                out.postTranslate(
                    (current.left - parent.scrollX).toFloat(),
                    (current.top - parent.scrollY).toFloat(),
                )
                current = parent
            }
            return true
        }
    }
}

/**
 * Draws a [GlassBackdrop], blurred, into the area of a glass surface. The blur reads a margin
 * around the area, so its edge blends with what lies just outside instead of fading out.
 */
class BackdropBlur(private val radius: Float) {
    private val node =
        RenderNode("GlassBlur").apply {
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
    private val inverse = Matrix()
    private val outline = Outline()
    private val clipPath = Path()
    private val clipRect = RectF()

    /**
     * Draws into [canvas] of the host the part of [backdrop] that lies behind [area] (with corner
     * [radii], or the [clip] path in the coordinates of the host when it is given);
     * [hostToContainer] maps the host to the backdrop's container.
     */
    @JvmOverloads
    fun draw(
        canvas: Canvas,
        backdrop: GlassBackdrop,
        hostToContainer: Matrix,
        area: RectF,
        radii: FloatArray,
        clip: Path? = null,
    ) {
        if (!backdrop.hasContent || !hostToContainer.invert(inverse)) return
        val margin = ceil(radius * 1.5f)
        val left = floor(area.left - margin).toInt()
        val top = floor(area.top - margin).toInt()
        val right = ceil(area.right + margin).toInt()
        val bottom = ceil(area.bottom + margin).toInt()
        if (right <= left || bottom <= top) return

        node.setPosition(left, top, right, bottom)
        val recording = node.beginRecording(right - left, bottom - top)
        try {
            recording.translate(-left.toFloat(), -top.toFloat())
            recording.concat(inverse)
            recording.drawRenderNode(backdrop.node)
        } finally {
            node.endRecording()
        }

        clipPath.rewind()
        if (clip != null && !clip.isEmpty) {
            clipPath.set(clip)
            clipPath.offset(-left.toFloat(), -top.toFloat())
        } else {
            clipRect.set(area)
            clipRect.offset(-left.toFloat(), -top.toFloat())
            clipPath.addRoundRect(clipRect, radii, Path.Direction.CW)
        }
        outline.setPath(clipPath)
        node.setOutline(outline)
        node.setClipToOutline(true)
        canvas.drawRenderNode(node)
    }

    /** Drops the last drawing. */
    fun release() {
        if (node.hasDisplayList()) node.discardDisplayList()
    }
}
