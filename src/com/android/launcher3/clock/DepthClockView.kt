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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.icu.text.DisplayContext
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.SimpleBroadcastReceiver
import java.text.DecimalFormatSymbols
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The live clock of the home screen, "Depth".
 *
 * The time is drawn in white digits with a depth under them in tones of the wallpaper (the
 * system palette), over a soft shadow. At every new minute the changed digits sink into the
 * screen and the new ones surface from the depth. A neon robot lives behind the digits: it peeks
 * over one of them, ducks when the minute changes and peeks again over another digit; tapping the
 * clock makes it jump, cheer, wave or hop to the next digit.
 *
 * Every size comes from the size of the clock: the digits, the depth, the date, the robot, its
 * tubes of light and its jumps all grow and shrink together when the clock is resized, smoothly.
 * The digits grow up to a part of the screen only, so a higher clock is roomier, not huge.
 */
class DepthClockView(context: Context) : View(context) {

    /** Called with the time and the date to read out: at once, then when they change */
    var onTimeDescriptionChanged: ((String) -> Unit)? = null
        set(value) {
            field = value
            if (description.isNotEmpty()) value?.invoke(description)
        }

    // Digits

    private val digitTypeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 500, false)
    private val facePaint = digitPaint().apply { color = Color.WHITE }
    private val depthPaint = digitPaint()
    private val shadowPaint = digitPaint().apply { color = Color.BLACK }
    private val datePaint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            color = DATE_COLOR
        }
    private val depthColors = IntArray(DEPTH_LAYERS)
    private var colorsVersion = 0
    private var shadowBlurPx = -1
    private val glyphChars = CharArray(1)
    private val tmpRect = Rect()

    /** Height of the digits and width of a digit, as fractions of the font size */
    private var capEm = 0.71f
    private var slotEm = 0.6f

    private val statics = arrayOfNulls<Glyph>(MAX_DIGITS)
    private val outgoing = ArrayList<Glyph>(MAX_DIGITS)
    private val freeGlyphs = ArrayList<Glyph>(MAX_DIGITS)
    private val colon = Glyph()
    private var digitCount = MAX_DIGITS
    private var colonFromCount = MAX_DIGITS
    private var digitsText = ""
    private var digitAnimator: ValueAnimator? = null
    /** Time elapsed in the current change of digits, in milliseconds of the animation */
    private var digitMs = 0f

    // Time and date

    private var zeroDigit = '0'
    private var separator = ':'
    private var padHour24 = true
    private var dateFormat: android.icu.text.DateFormat? = null
    private var timeFormat: java.text.DateFormat? = null
    private var dateText = ""
    private var description = ""
    private var timeReceiver: SimpleBroadcastReceiver? = null

    // Layout

    private val metrics = Metrics()
    private val fromMetrics = Metrics()
    private val targetMetrics = Metrics()
    private var metricsAnimator: ValueAnimator? = null
    private var roomAbove = 0f
    private val minDateSize =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)

    // Robot

    private val robot = NeonRobot()
    private val pose = RobotPose().apply { rest(MAX_DIGITS - 1f, PEEK) }
    /** The digit the robot peeks over */
    private var slot = MAX_DIGITS - 1
    private var script: Script? = null
    private var pendingPoke = false
    private var lastReaction = -1
    private var armsAnimator: Animator? = null
    private var antennaAnimator: Animator? = null
    private var blinkAnimator: Animator? = null
    private var lookAnimator: Animator? = null
    private var squashAnimator: Animator? = null
    private val random = Random(System.nanoTime())
    private val idleRunnable = Runnable { idle() }

    private var active = false

    // Touch

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var tracking = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        refreshFormats()
        measureFont()
        updateColors()
        refreshTime(animate = false)
    }

    /**
     * Whether the clock is shown on the home screen: it moves only then; otherwise it rests and
     * shows the time still.
     */
    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active) {
            refreshTime(animate = false)
            scheduleIdle()
        } else {
            rest()
        }
    }

    /** Room above the clock in which the robot can jump, in pixels */
    fun setRoomAbove(room: Int) {
        roomAbove = room.toFloat()
    }

    /** The robot reacts to a tap: one of its moves, never the same twice in a row */
    fun poke() {
        if (!active || !ValueAnimator.areAnimatorsEnabled()) return
        if (script != null) {
            // One tap waits for the current move to end
            pendingPoke = true
            return
        }
        var reaction = random.nextInt(REACTIONS)
        if (reaction == lastReaction) reaction = (reaction + 1 + random.nextInt(REACTIONS - 1)) % REACTIONS
        lastReaction = reaction
        runScript(
            when (reaction) {
                0 -> hopAndCheer()
                1 -> waveHello()
                2 -> hopToNextDigit()
                3 -> doubleHop()
                else -> lookAround()
            }
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        timeReceiver =
            SimpleBroadcastReceiver(context.applicationContext, UI_HELPER_EXECUTOR, MAIN_EXECUTOR) {
                    onTimeIntent(it)
                }
                .register(
                    SimpleBroadcastReceiver.actionsFilter(
                        Intent.ACTION_TIME_TICK,
                        Intent.ACTION_TIME_CHANGED,
                        Intent.ACTION_TIMEZONE_CHANGED,
                        Intent.ACTION_DATE_CHANGED,
                    )
                )
        refreshFormats()
        refreshTime(animate = false)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        timeReceiver?.close()
        timeReceiver = null
        active = false
        rest()
        metricsAnimator?.end()
        statics.forEach { it?.node?.discardDisplayList() }
        colon.node.discardDisplayList()
        (statics.filterNotNull() + colon).forEach { it.invalidateRecording() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshFormats()
        measureFont()
        updateColors()
        refreshTime(animate = false)
        relayout(animate = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        relayout(animate = oldw > 0 && oldh > 0 && active)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                tracking = true
            }
            MotionEvent.ACTION_MOVE ->
                if (tracking && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    tracking = false
                }
            MotionEvent.ACTION_UP -> {
                if (
                    tracking &&
                        event.eventTime - downTime < ViewConfiguration.getLongPressTimeout()
                ) {
                    performClick()
                }
                tracking = false
            }
            MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        poke()
        return true
    }

    // Time

    private fun onTimeIntent(intent: Intent) {
        // The time zone, the 24 hour format (sent with TIME_CHANGED) or the date may change
        if (intent.action != Intent.ACTION_TIME_TICK) refreshFormats()
        refreshTime(animate = true)
    }

    /** Reads the formats of the locale: digits, separator, leading zero, date */
    private fun refreshFormats() {
        val locale = resources.configuration.locales.get(0) ?: Locale.getDefault()
        zeroDigit = DecimalFormatSymbols.getInstance(locale).zeroDigit
        val pattern24 = DateFormat.getBestDateTimePattern(locale, "Hm")
        padHour24 = pattern24.contains("HH")
        separator =
            pattern24.firstOrNull { !it.isLetter() && !it.isWhitespace() && it != '\'' } ?: ':'
        colon.ch = separator
        dateFormat =
            android.icu.text.DateFormat.getInstanceForSkeleton("EEEEdMMMM", locale).apply {
                setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE)
            }
        timeFormat = DateFormat.getTimeFormat(context)
    }

    private fun refreshTime(animate: Boolean) {
        val now = Date()
        val calendar = Calendar.getInstance().apply { time = now }
        val is24 = DateFormat.is24HourFormat(context)
        val hour =
            if (is24) calendar.get(Calendar.HOUR_OF_DAY)
            else calendar.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val minute = calendar.get(Calendar.MINUTE)
        val digits = buildString {
            if (hour >= 10 || (is24 && padHour24)) append(digit(hour / 10))
            append(digit(hour % 10))
            append(digit(minute / 10))
            append(digit(minute % 10))
        }

        val date = dateFormat?.format(now).orEmpty()
        if (date != dateText) {
            dateText = date
            invalidate()
        }
        val spoken = (timeFormat?.format(now) ?: digits) + ", " + date
        if (spoken != description) {
            description = spoken
            onTimeDescriptionChanged?.invoke(spoken)
        }
        if (digits != digitsText) changeDigits(digits, animate)
    }

    private fun digit(value: Int): Char = zeroDigit + value

    // Digits

    private fun changeDigits(digits: String, animate: Boolean) {
        val moving =
            animate &&
                active &&
                digitsText.isNotEmpty() &&
                width > 0 &&
                ValueAnimator.areAnimatorsEnabled()
        digitAnimator?.end()
        val count = digits.length
        val countChanged = count != digitCount
        var order = 0
        for (i in 0 until MAX_DIGITS) {
            val old = statics[i]
            val ch = if (i < count) digits[i] else null
            if (old == null && ch == null) continue
            if (old != null && ch != null && !countChanged && old.ch == ch) continue
            val delay = order * STAGGER_MS
            if (old != null) {
                if (moving) {
                    old.phase = PHASE_OUT
                    old.delay = delay
                    outgoing.add(old)
                } else {
                    release(old)
                }
            }
            statics[i] =
                ch?.let { c ->
                    obtainGlyph().apply {
                        this.ch = c
                        this.slot = i
                        this.count = count
                        phase = if (moving) PHASE_IN else PHASE_STATIC
                        this.delay = delay + SURFACE_DELAY_MS
                    }
                }
            order++
        }
        digitsText = digits
        colonFromCount = digitCount
        digitCount = count
        slot = slot.coerceAtMost(count - 1)
        if (countChanged) relayout(animate = moving)

        if (!moving || order == 0) {
            finishDigits()
            invalidate()
            return
        }

        // The robot ducks before the digits change, then peeks over another digit
        val duck = pose.lift > HIDDEN + 0.01f
        playMinuteChange(order, if (duck) DUCK_MS else 0L)

        val total = (order - 1) * STAGGER_MS + SURFACE_DELAY_MS + SURFACE_MS
        digitMs = 0f
        digitAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = total.toLong()
                startDelay = if (duck) DUCK_MS else 0L
                interpolator = LINEAR
                addUpdateListener {
                    digitMs = it.animatedFraction * total
                    invalidate()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (digitAnimator === animation) {
                                digitAnimator = null
                                finishDigits()
                                invalidate()
                            }
                        }
                    }
                )
                start()
            }
    }

    private fun finishDigits() {
        outgoing.forEach { release(it) }
        outgoing.clear()
        statics.forEach { it?.phase = PHASE_STATIC }
        colonFromCount = digitCount
        digitMs = 0f
    }

    private fun obtainGlyph(): Glyph =
        if (freeGlyphs.isEmpty()) Glyph() else freeGlyphs.removeAt(freeGlyphs.size - 1)

    private fun release(glyph: Glyph) {
        glyph.phase = PHASE_STATIC
        glyph.invalidateRecording()
        freeGlyphs.add(glyph)
    }

    // Layout

    private fun measureFont() {
        val paint = Paint(facePaint).apply { textSize = 100f }
        val digits = String(CharArray(10) { zeroDigit + it })
        paint.getTextBounds(digits, 0, digits.length, tmpRect)
        capEm = (-tmpRect.top / 100f).takeIf { it in 0.4f..1f } ?: 0.71f
        var advance = 0f
        for (c in digits) advance = max(advance, paint.measureText(c.toString()))
        slotEm = (advance / 100f).coerceIn(0.45f, 0.8f) * SLOT_SPACING
        (statics.filterNotNull() + colon).forEach { it.invalidateRecording() }
    }

    private fun relayout(animate: Boolean) {
        if (width == 0 || height == 0) return
        computeMetrics(width.toFloat(), height.toFloat(), digitCount, targetMetrics)
        metricsAnimator?.cancel()
        metricsAnimator = null
        if (!animate || metrics.fs <= 0f || !ValueAnimator.areAnimatorsEnabled()) {
            metrics.set(targetMetrics)
            invalidate()
            return
        }
        fromMetrics.set(metrics)
        metricsAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = RESIZE_MS
                interpolator = RESIZE
                addUpdateListener {
                    metrics.interpolate(fromMetrics, targetMetrics, it.animatedValue as Float)
                    invalidate()
                }
                start()
            }
    }

    /**
     * Lays the clock out in [width] x [height]: from the top, room for the robot to stand and
     * jump, the digits, their depth and the date; as large as fits, centered.
     */
    private fun computeMetrics(width: Float, height: Float, count: Int, out: Metrics) {
        val rowEm = count * slotEm + COLON_EM
        val headEm = ROBOT_CAP * capEm * JUMP_ZONE
        val fixedEm = headEm + capEm + DEPTH_EM + DATE_GAP_EM
        val screen = resources.displayMetrics.let { min(it.widthPixels, it.heightPixels) }
        var fs =
            minOf(
                width * WIDTH_FILL / rowEm,
                screen * MAX_SCREEN_FILL / rowEm,
                height / (fixedEm + DATE_EM * DATE_LINE),
            )
        val dateSize = max(fs * DATE_EM, minDateSize)
        fs = min(fs, (height - dateSize * DATE_LINE) / fixedEm).coerceAtLeast(0f)
        val stack = fs * fixedEm + dateSize * DATE_LINE
        val top = ((height - stack) / 2f).coerceAtLeast(0f)
        out.fs = fs
        out.centerX = width / 2f
        out.baseline = top + fs * (headEm + capEm)
        out.dateSize = dateSize
        out.dateBaseline = out.baseline + fs * (DEPTH_EM + DATE_GAP_EM) + dateSize * DATE_ASCENT
    }

    private fun slotXEm(count: Int, index: Int): Float {
        var x = -(count * slotEm + COLON_EM) / 2f + slotEm * (index + 0.5f)
        if (index >= count - 2) x += COLON_EM
        return x
    }

    private fun colonXEm(count: Int): Float =
        -(count * slotEm + COLON_EM) / 2f + (count - 2) * slotEm + COLON_EM / 2f

    /** Horizontal position of the robot, between the digits it moves across */
    private fun robotXEm(pos: Float): Float {
        val p = pos.coerceIn(0f, digitCount - 1f)
        val i = floor(p).toInt().coerceAtMost(digitCount - 2)
        val f = p - i
        return slotXEm(digitCount, i) * (1f - f) + slotXEm(digitCount, i + 1) * f
    }

    // Drawing

    override fun onDraw(canvas: Canvas) {
        val m = metrics
        if (m.fs <= 0f) return
        if (facePaint.textSize != m.fs) setFontSize(m.fs)
        drawRobot(canvas, m)
        drawDate(canvas, m)
        for (glyph in outgoing) drawGlyph(canvas, glyph, m, slotXEm(glyph.count, glyph.slot), m.baseline)
        for (glyph in statics) {
            if (glyph != null) drawGlyph(canvas, glyph, m, slotXEm(glyph.count, glyph.slot), m.baseline)
        }
        val colonX =
            if (colonFromCount == digitCount) colonXEm(digitCount)
            else {
                val t = EASE_IN_OUT.getInterpolation((digitMs / COLON_MOVE_MS).coerceIn(0f, 1f))
                colonXEm(colonFromCount) + (colonXEm(digitCount) - colonXEm(colonFromCount)) * t
            }
        drawGlyph(canvas, colon, m, colonX, m.baseline - COLON_RAISE_EM * m.fs)
    }

    private fun setFontSize(fs: Float) {
        facePaint.textSize = fs
        depthPaint.textSize = fs
        shadowPaint.textSize = fs
        val blur = (SHADOW_BLUR_EM * fs).roundToInt()
        if (blur != shadowBlurPx) {
            shadowBlurPx = blur
            shadowPaint.maskFilter =
                if (blur > 0) BlurMaskFilter(blur.toFloat(), BlurMaskFilter.Blur.NORMAL) else null
        }
    }

    private fun drawRobot(canvas: Canvas, m: Metrics) {
        val cap = capEm * m.fs
        val height = ROBOT_CAP * cap
        val ground = m.baseline - cap * GROUND
        val bottom = ground - pose.lift * height
        if (bottom - height * pose.squashY >= ground) return
        val x = m.centerX + robotXEm(pose.pos) * m.fs
        val save = canvas.save()
        // Behind the digits: only what is above their top shows
        canvas.clipRect(-width.toFloat(), -roomAbove - height * 3f, width * 2f, ground)
        robot.draw(canvas, x, bottom, height, pose)
        canvas.restoreToCount(save)
    }

    private fun drawDate(canvas: Canvas, m: Metrics) {
        if (dateText.isEmpty()) return
        var size = m.dateSize
        datePaint.textSize = size
        val maxWidth = width * 0.94f
        val textWidth = datePaint.measureText(dateText)
        if (textWidth > maxWidth) {
            size *= maxWidth / textWidth
            datePaint.textSize = size
        }
        datePaint.setShadowLayer(size * 0.3f, 0f, size * 0.08f, DATE_SHADOW)
        canvas.drawText(dateText, m.centerX, m.dateBaseline, datePaint)
    }

    /**
     * Draws a digit (or the separator) at [xEm] from the center: sinking into the screen,
     * surfacing from the depth or still. A sinking digit shrinks with the distance, fades and
     * blurs; a surfacing one comes from deep, slightly past the screen and back, while its depth
     * grows under it.
     */
    private fun drawGlyph(canvas: Canvas, glyph: Glyph, m: Metrics, xEm: Float, baseline: Float) {
        var scale = 1f
        var alpha = 1f
        var blurEm = 0f
        var depth = 1f
        when (glyph.phase) {
            PHASE_OUT -> {
                val p = ((digitMs - glyph.delay) / SINK_MS).coerceIn(0f, 1f)
                val e = SINK.getInterpolation(p)
                scale = perspective(-SINK_Z * e)
                alpha = 1f - e
                blurEm = SINK_BLUR * e
            }
            PHASE_IN -> {
                val p = (digitMs - glyph.delay) / SURFACE_MS
                if (p <= 0f) return
                val q = min(p, 1f)
                val z =
                    if (q < 0.75f) lerp(-SURFACE_Z, OVERSHOOT_Z, SURFACE.getInterpolation(q / 0.75f))
                    else lerp(OVERSHOOT_Z, 0f, SURFACE.getInterpolation((q - 0.75f) / 0.25f))
                scale = perspective(z)
                alpha = if (q < 0.55f) SURFACE.getInterpolation(q / 0.55f) else 1f
                blurEm = if (q < 0.75f) SURFACE_BLUR * (1f - SURFACE.getInterpolation(q / 0.75f)) else 0f
                depth = SURFACE.getInterpolation(q)
            }
        }
        if (alpha <= 0.004f) return

        val fs = m.fs
        val cap = capEm * fs
        val x = m.centerX + xEm * fs
        val left = floor(x - fs * 0.62f).toInt()
        val top = floor(baseline - cap - fs * 0.25f).toInt()
        val right = (x + fs * 0.7f).toInt() + 1
        val bottom = (baseline + fs * 0.45f).toInt() + 1
        val pivotY = baseline - cap / 2f

        if (!canvas.isHardwareAccelerated) {
            val save = canvas.save()
            canvas.scale(scale, scale, x, pivotY)
            if (alpha < 1f) {
                canvas.saveLayerAlpha(
                    left.toFloat(),
                    top.toFloat(),
                    right.toFloat(),
                    bottom.toFloat(),
                    (alpha * 255f).roundToInt(),
                )
            }
            drawGlyphContent(canvas, glyph.ch, x, baseline, fs, depth)
            canvas.restoreToCount(save)
            return
        }

        val node = glyph.node
        val localX = x - left
        val localBaseline = baseline - top
        // The renderer drops the display lists of every node of the window when the window is
        // no longer shown (the home screen goes to the background, the memory is trimmed): an
        // emptied node is recorded again, else the digit would be drawn as nothing
        if (
            !node.hasDisplayList() ||
                glyph.recordedCh != glyph.ch ||
                glyph.recordedFs != fs ||
                glyph.recordedDepth != depth ||
                glyph.recordedX != localX ||
                glyph.recordedBaseline != localBaseline ||
                glyph.recordedColors != colorsVersion
        ) {
            val recording = node.beginRecording(right - left, bottom - top)
            drawGlyphContent(recording, glyph.ch, localX, localBaseline, fs, depth)
            node.endRecording()
            glyph.recordedCh = glyph.ch
            glyph.recordedFs = fs
            glyph.recordedDepth = depth
            glyph.recordedX = localX
            glyph.recordedBaseline = localBaseline
            glyph.recordedColors = colorsVersion
        }
        node.setPosition(left, top, right, bottom)
        node.setPivotX(localX)
        node.setPivotY(pivotY - top)
        node.setScaleX(scale)
        node.setScaleY(scale)
        node.setAlpha(alpha)
        val blur = blurEm * fs
        if (abs(blur - glyph.recordedBlur) > 0.25f || (blur < 0.5f) != (glyph.recordedBlur < 0.5f)) {
            node.setRenderEffect(
                if (blur >= 0.5f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL)
                else null
            )
            glyph.recordedBlur = blur
        }
        canvas.drawRenderNode(node)
    }

    /** The white face of the digit over its depth in tones of the wallpaper, over a shadow */
    private fun drawGlyphContent(
        canvas: Canvas,
        ch: Char,
        x: Float,
        baseline: Float,
        fs: Float,
        depth: Float,
    ) {
        glyphChars[0] = ch
        if (depth > 0.01f) {
            shadowPaint.alpha = (SHADOW_ALPHA * depth * 255f).roundToInt()
            canvas.drawText(glyphChars, 0, 1, x, baseline + SHADOW_DY_EM * fs * depth, shadowPaint)
            for (k in DEPTH_LAYERS downTo 1) {
                depthPaint.color = depthColors[k - 1]
                depthPaint.alpha = (depth * 255f).roundToInt()
                canvas.drawText(
                    glyphChars,
                    0,
                    1,
                    x + k * DEPTH_DX_EM * fs * depth,
                    baseline + k * DEPTH_DY_EM * fs * depth,
                    depthPaint,
                )
            }
        }
        canvas.drawText(glyphChars, 0, 1, x, baseline, facePaint)
    }

    private fun updateColors() {
        depthColors[0] = context.getColor(android.R.color.system_accent1_400)
        depthColors[1] = context.getColor(android.R.color.system_accent1_500)
        depthColors[2] = context.getColor(android.R.color.system_accent1_600)
        depthColors[3] = context.getColor(android.R.color.system_accent1_700)
        val hsv = FloatArray(3)
        Color.colorToHSV(context.getColor(android.R.color.system_accent3_300), hsv)
        val hue = neonHue(hsv[0])
        robot.setColors(
            Color.HSVToColor(floatArrayOf(hue, NEON_SATURATION, 1f)),
            Color.HSVToColor(ROBOT_BODY_ALPHA, floatArrayOf(hue, 0.6f, 0.14f)),
        )
        colorsVersion++
        invalidate()
    }

    private fun digitPaint() =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = digitTypeface
            textAlign = Paint.Align.CENTER
            fontFeatureSettings = "'tnum'"
        }

    // Robot

    private val maxLift: Float
        get() {
            val m = if (targetMetrics.fs > 0f) targetMetrics else metrics
            val cap = capEm * m.fs
            val height = ROBOT_CAP * cap
            if (height <= 0f) return 0f
            // The head stays inside the page, stretched in a jump too
            return (m.baseline - cap * GROUND + roomAbove) / height - 1f - TOP_MARGIN
        }

    /** The minute changed: the robot ducks, waits for the new digits and peeks over another */
    private fun playMinuteChange(changed: Int, duck: Long) {
        cancelScript()
        runScript(
            listOf<() -> Animator>(
                {
                    playArms(relaxArms())
                    playSquash(relaxSquash())
                    liftTo(HIDDEN, duck, DUCK)
                },
                { pause(SWAP_WAIT_MS + (changed - 1) * STAGGER_MS.toLong()) },
                {
                    slot = otherDigit()
                    pose.pos = slot.toFloat()
                    pose.squashX = 1f
                    pose.squashY = 1f
                    liftTo(PEEK, 460, PEEK_UP, overshoot = 0.2f)
                },
                {
                    playAntenna(wiggle())
                    pause(250)
                },
                {
                    playLook(look(if (random.nextBoolean()) 1f else -1f, 1500))
                    pause(0)
                },
            )
        )
    }

    private fun hopAndCheer() =
        listOf<() -> Animator>(
            { liftTo(STAND, 260, PEEK_UP) },
            {
                playArms(cheer())
                jump(pose.pos, 0.78f, 460)
            },
            { pause(160) },
            { liftTo(PEEK, 300, EASE_IN) },
        )

    private fun waveHello() =
        listOf<() -> Animator>(
            { liftTo(RISE, 260, PEEK_UP) },
            {
                playAntenna(wiggle())
                playArms(wave())
                pause(1200)
            },
            { liftTo(PEEK, 300, EASE_IN) },
        )

    private fun hopToNextDigit() =
        listOf<() -> Animator>(
            { liftTo(STAND, 260, PEEK_UP) },
            {
                slot = nextDigit()
                jump(slot.toFloat(), 0.67f, 520)
            },
            {
                playArms(cheer())
                jump(pose.pos, 0.3f, 320, crouch = false)
            },
            { pause(220) },
            { liftTo(PEEK, 300, EASE_IN) },
        )

    private fun doubleHop() =
        listOf<() -> Animator>(
            { liftTo(STAND, 260, PEEK_UP) },
            { jump(pose.pos, 0.3f, 320) },
            {
                playArms(cheer())
                jump(pose.pos, 0.9f, 480, crouch = false)
            },
            {
                playArms(wave())
                pause(1200)
            },
            { liftTo(PEEK, 300, EASE_IN) },
        )

    private fun lookAround() =
        listOf<() -> Animator>(
            { liftTo(RISE, 300, PEEK_UP) },
            {
                playBlink(blink())
                playLook(look(-1f, 1300))
                pause(900)
            },
            {
                playLook(look(1f, 1300))
                playAntenna(wiggle())
                pause(1100)
            },
            {
                playBlink(blink())
                pause(260)
            },
            { liftTo(PEEK, 300, EASE_IN) },
        )

    private fun otherDigit(): Int {
        if (digitCount < 2) return 0
        val other = random.nextInt(digitCount - 1)
        return if (other >= slot) other + 1 else other
    }

    private fun nextDigit(): Int =
        when {
            slot <= 0 -> 1
            slot >= digitCount - 1 -> digitCount - 2
            random.nextBoolean() -> slot + 1
            else -> slot - 1
        }

    private fun liftTo(
        to: Float,
        duration: Long,
        interpolator: TimeInterpolator,
        overshoot: Float = 0f,
    ): Animator {
        val from = pose.lift
        val target = min(to, maxLift)
        val peak = min(target + overshoot, maxLift)
        return tween(duration, interpolator) { t ->
            pose.lift =
                when {
                    overshoot == 0f -> lerp(from, target, t)
                    t < 0.65f -> lerp(from, peak, t / 0.65f)
                    else -> lerp(peak, target, (t - 0.65f) / 0.35f)
                }
        }
    }

    /**
     * A jump to [toPos] landing on the digits, [height] robot heights high at most, lower when
     * the room above the clock is short: a crouch, the flight with a stretch, the landing.
     */
    private fun jump(toPos: Float, height: Float, duration: Long, crouch: Boolean = true): Animator {
        val fromPos = pose.pos
        val fromLift = pose.lift
        val toLift = min(STAND, maxLift)
        val h = min(height, maxLift - max(fromLift, toLift)).coerceAtLeast(0f)
        val flight =
            tween(duration, LINEAR) { t ->
                pose.pos = lerp(fromPos, toPos, t)
                pose.lift = lerp(fromLift, toLift, t) + 4f * h * t * (1f - t)
                pose.squashX = keyframes(t, FLIGHT_TIMES, FLIGHT_SX)
                pose.squashY = keyframes(t, FLIGHT_TIMES, FLIGHT_SY)
            }
        flight.addListener(
            object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) playSquash(landing())
                }
            }
        )
        if (!crouch) return flight
        playSquash(null)
        val sx = pose.squashX
        val sy = pose.squashY
        val crouching =
            tween(120, EASE_OUT) { t ->
                pose.squashX = lerp(sx, 1.12f, t)
                pose.squashY = lerp(sy, 0.8f, t)
            }
        return AnimatorSet().apply { playSequentially(crouching, flight) }
    }

    private fun landing(): Animator =
        tween(280, EASE_OUT) { t ->
            pose.squashX = keyframes(t, LANDING_TIMES, LANDING_SX)
            pose.squashY = keyframes(t, LANDING_TIMES, LANDING_SY)
        }

    private fun relaxSquash(): Animator {
        val sx = pose.squashX
        val sy = pose.squashY
        return tween(200, EASE_OUT) { t ->
            pose.squashX = lerp(sx, 1f, t)
            pose.squashY = lerp(sy, 1f, t)
        }
    }

    private fun relaxArms(): Animator {
        val l = pose.armL
        val r = pose.armR
        return tween(200, EASE_OUT) { t ->
            pose.armL = lerp(l, 0f, t)
            pose.armR = lerp(r, 0f, t)
        }
    }

    /** The right arm waves twice */
    private fun wave(): Animator {
        val angles = floatArrayOf(pose.armR, -150f, -115f, -150f, -115f, 0f)
        val left = pose.armL
        return tween(1200, EASE_IN_OUT) { t ->
            pose.armR = keyframes(t, WAVE_TIMES, angles)
            pose.armL = lerp(left, 0f, min(t * 4f, 1f))
        }
    }

    /** Both arms up */
    private fun cheer(): Animator {
        val left = floatArrayOf(pose.armL, 160f, 160f, 0f)
        val right = floatArrayOf(pose.armR, -160f, -160f, 0f)
        return tween(800, EASE_IN_OUT) { t ->
            pose.armL = keyframes(t, CHEER_TIMES, left)
            pose.armR = keyframes(t, CHEER_TIMES, right)
        }
    }

    private fun wiggle(): Animator {
        val angles = floatArrayOf(pose.antenna, -8f, 7f, -3f, 0f)
        return tween(650, LINEAR) { t -> pose.antenna = keyframes(t, WIGGLE_TIMES, angles) }
    }

    private fun blink(): Animator =
        tween(220, LINEAR) { t -> pose.blink = keyframes(t, BLINK_TIMES, BLINK_VALUES) }

    private fun look(direction: Float, duration: Long): Animator {
        val values = floatArrayOf(pose.look, LOOK_OFFSET * direction, LOOK_OFFSET * direction, 0f)
        return tween(duration, EASE_IN_OUT) { t -> pose.look = keyframes(t, LOOK_TIMES, values) }
    }

    private fun playArms(animator: Animator?) {
        armsAnimator?.cancel()
        armsAnimator = animator?.also { it.start() }
    }

    private fun playAntenna(animator: Animator?) {
        antennaAnimator?.cancel()
        antennaAnimator = animator?.also { it.start() }
    }

    private fun playBlink(animator: Animator?) {
        blinkAnimator?.cancel()
        blinkAnimator = animator?.also { it.start() }
    }

    private fun playLook(animator: Animator?) {
        lookAnimator?.cancel()
        lookAnimator = animator?.also { it.start() }
    }

    private fun playSquash(animator: Animator?) {
        squashAnimator?.cancel()
        squashAnimator = animator?.also { it.start() }
    }

    private fun runScript(steps: List<() -> Animator>) {
        script = Script(steps).also { it.next() }
    }

    private fun cancelScript() {
        script?.cancel()
        script = null
    }

    private fun onScriptEnd(ended: Script) {
        if (script !== ended) return
        script = null
        if (pendingPoke) {
            pendingPoke = false
            poke()
        }
    }

    /** Idle: the robot blinks, looks around, moves its antennae, every few seconds */
    private fun idle() {
        if (!active) return
        if (
            script == null &&
                ValueAnimator.areAnimatorsEnabled() &&
                context.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true
        ) {
            playBlink(blink())
            val r = random.nextFloat()
            if (r < 0.3f) playLook(look(if (random.nextBoolean()) 1f else -1f, 1500))
            else if (r < 0.5f) playAntenna(wiggle())
        }
        scheduleIdle()
    }

    private fun scheduleIdle() {
        removeCallbacks(idleRunnable)
        if (active) postDelayed(idleRunnable, IDLE_MIN_MS + random.nextLong(IDLE_SPREAD_MS))
    }

    /** Stops every move: the time stands still and the robot peeks over its digit */
    private fun rest() {
        removeCallbacks(idleRunnable)
        pendingPoke = false
        cancelScript()
        playArms(null)
        playAntenna(null)
        playBlink(null)
        playLook(null)
        playSquash(null)
        digitAnimator?.end()
        pose.rest(slot.toFloat(), PEEK)
        invalidate()
    }

    private fun tween(
        duration: Long,
        interpolator: TimeInterpolator,
        update: (Float) -> Unit,
    ): ValueAnimator =
        ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener {
                update(it.animatedValue as Float)
                invalidate()
            }
        }

    private fun pause(duration: Long): Animator =
        ValueAnimator.ofFloat(0f, 1f).apply { this.duration = duration }

    /** Runs moves one after another; each move is made when it starts, from the current pose */
    private inner class Script(steps: List<() -> Animator>) : AnimatorListenerAdapter() {
        private val steps = ArrayDeque(steps)
        private var current: Animator? = null
        private var cancelled = false

        fun next() {
            if (cancelled) return
            val step = steps.removeFirstOrNull()
            if (step == null) {
                current = null
                onScriptEnd(this)
                return
            }
            val animator = step()
            current = animator
            animator.addListener(this)
            animator.start()
        }

        fun cancel() {
            cancelled = true
            current?.cancel()
        }

        override fun onAnimationEnd(animation: Animator) {
            animation.removeListener(this)
            if (!cancelled && animation === current) next()
        }
    }

    /** The layout of the clock, in pixels */
    private class Metrics {
        var fs = 0f
        var centerX = 0f
        var baseline = 0f
        var dateSize = 0f
        var dateBaseline = 0f

        fun set(other: Metrics) {
            fs = other.fs
            centerX = other.centerX
            baseline = other.baseline
            dateSize = other.dateSize
            dateBaseline = other.dateBaseline
        }

        fun interpolate(from: Metrics, to: Metrics, t: Float) {
            fs = lerp(from.fs, to.fs, t)
            centerX = lerp(from.centerX, to.centerX, t)
            baseline = lerp(from.baseline, to.baseline, t)
            dateSize = lerp(from.dateSize, to.dateSize, t)
            dateBaseline = lerp(from.dateBaseline, to.dateBaseline, t)
        }
    }

    /** A digit or the separator, recorded once in a [RenderNode] and moved by its properties */
    private class Glyph {
        val node = RenderNode("DepthClockGlyph").apply { setHasOverlappingRendering(true) }
        var ch = ' '
        var slot = 0
        var count = MAX_DIGITS
        var phase = PHASE_STATIC
        var delay = 0f

        var recordedCh = 0.toChar()
        var recordedFs = -1f
        var recordedDepth = -1f
        var recordedX = Float.NaN
        var recordedBaseline = Float.NaN
        var recordedColors = -1
        var recordedBlur = 0f

        fun invalidateRecording() {
            recordedCh = 0.toChar()
            recordedFs = -1f
            recordedBlur = 0f
            node.setRenderEffect(null)
        }
    }

    private companion object {
        const val MAX_DIGITS = 4
        const val REACTIONS = 5

        const val PHASE_STATIC = 0
        const val PHASE_OUT = 1
        const val PHASE_IN = 2

        // Sizes, as fractions of the font size (em), from a design drawn at 112 units per em
        const val SLOT_SPACING = 1.04f
        const val COLON_EM = 0.28f
        const val COLON_RAISE_EM = 0.05f
        const val DEPTH_LAYERS = 4
        const val DEPTH_DX_EM = 1f / 112f
        const val DEPTH_DY_EM = 1.5f / 112f
        const val DEPTH_EM = DEPTH_LAYERS * DEPTH_DY_EM
        const val SHADOW_DY_EM = 16f / 112f
        const val SHADOW_BLUR_EM = 19f / 112f
        const val SHADOW_ALPHA = 0.45f
        const val DATE_EM = 17f / 112f
        const val DATE_LINE = 1.3f
        const val DATE_ASCENT = 0.95f
        const val DATE_GAP_EM = 0.1f
        const val WIDTH_FILL = 0.92f
        /**
         * The digits never get wider than this part of the shorter side of the screen: a higher
         * clock gets roomier, not huge
         */
        const val MAX_SCREEN_FILL = 0.56f
        val DATE_COLOR = Color.argb(224, 255, 255, 255)
        val DATE_SHADOW = Color.argb(90, 0, 0, 0)

        // The depth: a perspective of 420 units, digits sinking 300 units, surfacing from 360
        const val PERSPECTIVE = 420f / 112f
        const val SINK_Z = 300f / 112f
        const val SURFACE_Z = 360f / 112f
        const val OVERSHOOT_Z = 26f / 112f
        const val SINK_BLUR = 8f / 112f
        const val SURFACE_BLUR = 10f / 112f
        const val SINK_MS = 600f
        const val SURFACE_MS = 950f
        const val SURFACE_DELAY_MS = 260f
        const val STAGGER_MS = 90f
        const val COLON_MOVE_MS = 600f
        const val RESIZE_MS = 360L

        // The robot, in robot heights; its height is a part of the height of the digits
        const val ROBOT_CAP = 0.64f
        const val JUMP_ZONE = 1.45f
        const val GROUND = 0.98f
        const val TOP_MARGIN = 0.14f
        const val PEEK = -0.42f
        const val HIDDEN = -1.12f
        const val STAND = 0f
        const val RISE = -0.1f
        const val DUCK_MS = 240L
        const val SWAP_WAIT_MS = 1050L
        const val LOOK_OFFSET = 6f
        const val NEON_SATURATION = 0.58f
        const val ROBOT_BODY_ALPHA = 235
        const val IDLE_MIN_MS = 2000L
        const val IDLE_SPREAD_MS = 3500L

        val LINEAR: TimeInterpolator = LinearInterpolator()
        val EASE_IN: TimeInterpolator = PathInterpolator(0.42f, 0f, 1f, 1f)
        val EASE_OUT: TimeInterpolator = PathInterpolator(0f, 0f, 0.58f, 1f)
        val EASE_IN_OUT: TimeInterpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)
        val SINK: TimeInterpolator = PathInterpolator(0.5f, 0f, 0.9f, 0.6f)
        val SURFACE: TimeInterpolator = PathInterpolator(0.2f, 0.8f, 0.25f, 1f)
        val PEEK_UP: TimeInterpolator = PathInterpolator(0.2f, 0.8f, 0.3f, 1f)
        val DUCK: TimeInterpolator = PathInterpolator(0.5f, 0f, 1f, 1f)
        val RESIZE: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

        val FLIGHT_TIMES = floatArrayOf(0f, 0.25f, 0.85f, 1f)
        val FLIGHT_SX = floatArrayOf(1.12f, 0.92f, 1f, 1f)
        val FLIGHT_SY = floatArrayOf(0.8f, 1.1f, 1f, 1f)
        val LANDING_TIMES = floatArrayOf(0f, 0.55f, 1f)
        val LANDING_SX = floatArrayOf(1.18f, 0.96f, 1f)
        val LANDING_SY = floatArrayOf(0.78f, 1.06f, 1f)
        val WAVE_TIMES = floatArrayOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f)
        val CHEER_TIMES = floatArrayOf(0f, 0.35f, 0.7f, 1f)
        val WIGGLE_TIMES = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        val BLINK_TIMES = floatArrayOf(0f, 0.5f, 1f)
        val BLINK_VALUES = floatArrayOf(1f, 0.1f, 1f)
        val LOOK_TIMES = floatArrayOf(0f, 0.15f, 0.8f, 1f)

        fun lerp(from: Float, to: Float, t: Float) = from + (to - from) * t

        fun perspective(z: Float) = PERSPECTIVE / (PERSPECTIVE - z)

        /** The value at [t] of the keyframes [values] at [times], linear in between */
        fun keyframes(t: Float, times: FloatArray, values: FloatArray): Float {
            if (t <= times[0]) return values[0]
            for (i in 1 until times.size) {
                if (t <= times[i]) {
                    return lerp(values[i - 1], values[i], (t - times[i - 1]) / (times[i] - times[i - 1]))
                }
            }
            return values[values.size - 1]
        }

        /** A hue of the wallpaper for the light of the robot, never a green */
        fun neonHue(hue: Float): Float =
            when {
                hue >= 70f && hue < 120f -> 45f
                hue >= 120f && hue <= 170f -> 190f
                else -> hue
            }
    }
}
