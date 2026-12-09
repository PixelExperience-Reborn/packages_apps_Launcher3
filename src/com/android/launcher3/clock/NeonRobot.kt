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

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** Where the robot is and what it does, in the units of [NeonRobot] */
class RobotPose {
    /** Horizontal position in digit slots: 0 is the center of the first digit, 1 of the second */
    @JvmField var pos = 0f
    /** Height of the feet above the top of the digits, in robot heights */
    @JvmField var lift = 0f
    @JvmField var squashX = 1f
    @JvmField var squashY = 1f
    /** Rotation of the arms around the shoulders, in degrees, clockwise */
    @JvmField var armL = 0f
    @JvmField var armR = 0f
    @JvmField var antenna = 0f
    /** Vertical scale of the eyes: 1 open, 0 closed */
    @JvmField var blink = 1f
    /** Horizontal offset of the eyes, in units of the drawing */
    @JvmField var look = 0f

    fun rest(slot: Float, restLift: Float) {
        pos = slot
        lift = restLift
        squashX = 1f
        squashY = 1f
        armL = 0f
        armR = 0f
        antenna = 0f
        blink = 1f
        look = 0f
    }
}

/**
 * The robot of the clock, drawn as a neon sign: tubes of light around a dark body.
 *
 * The robot is a new drawing after the Android robot, which is reproduced or modified from work
 * created and shared by Google and used according to terms described in the Creative Commons 3.0
 * Attribution License.
 *
 * The drawing is 100 units wide and 116 units high, the feet at the bottom center; every size of
 * the drawing, the tubes and the glow included, scales with the height it is drawn at.
 */
class NeonRobot {

    private val legs =
        Path().apply {
            addRoundRect(RectF(31f, 86f, 43f, 114f), 6f, 6f, Path.Direction.CW)
            addRoundRect(RectF(57f, 86f, 69f, 114f), 6f, 6f, Path.Direction.CW)
        }
    private val body =
        Path().apply {
            moveTo(19f, 55f)
            lineTo(81f, 55f)
            quadTo(84f, 55f, 84f, 58f)
            lineTo(84f, 84f)
            quadTo(84f, 96f, 72f, 96f)
            lineTo(28f, 96f)
            quadTo(16f, 96f, 16f, 84f)
            lineTo(16f, 58f)
            quadTo(16f, 55f, 19f, 55f)
            close()
            // The head: a half disc over the body
            moveTo(16f, 50f)
            arcTo(RectF(16f, 16f, 84f, 84f), 180f, 180f, false)
            close()
        }
    private val armLeft =
        Path().apply { addRoundRect(RectF(3f, 56f, 13f, 86f), 5f, 5f, Path.Direction.CW) }
    private val armRight =
        Path().apply { addRoundRect(RectF(87f, 56f, 97f, 86f), 5f, 5f, Path.Direction.CW) }
    private val antennae =
        Path().apply {
            moveTo(36f, 22f)
            lineTo(28f, 8f)
            moveTo(64f, 22f)
            lineTo(72f, 8f)
        }
    private val eyes =
        Path().apply {
            addCircle(37f, 36f, 4f, Path.Direction.CW)
            addCircle(63f, 36f, 4f, Path.Direction.CW)
        }

    private val shape = Path()
    private val antennaShape = Path()
    private val eyeShape = Path()
    private val matrix = Matrix()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bloomPaint = strokePaint(width = 13f, blur = 11f)
    private val glowPaint = strokePaint(width = 6.5f, blur = 4.5f)
    private val tubePaint = strokePaint(width = 3.4f, blur = 0f)
    private val corePaint = strokePaint(width = 1.2f, blur = 0f)
    private val eyeGlowPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
        }
    private val eyeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Sets the color of the light ([neon]) and of the body ([dark]) */
    fun setColors(neon: Int, dark: Int) {
        fillPaint.color = dark
        bloomPaint.color = withAlpha(neon, 0.38f)
        glowPaint.color = withAlpha(neon, 0.75f)
        tubePaint.color = neon
        corePaint.color = blend(neon, Color.WHITE, 0.75f)
        eyeGlowPaint.color = neon
        eyeCorePaint.color = blend(neon, Color.WHITE, 0.85f)
    }

    /** Draws the robot with its feet at ([x], [bottom]), [height] pixels high */
    fun draw(canvas: Canvas, x: Float, bottom: Float, height: Float, pose: RobotPose) {
        if (height <= 0f) return
        val scale = height / HEIGHT
        val save = canvas.save()
        canvas.translate(x, bottom)
        canvas.scale(pose.squashX * scale, pose.squashY * scale)
        canvas.translate(-WIDTH / 2f, -HEIGHT)

        // The legs first: the body covers their tops
        drawNeon(canvas, legs, fill = true)

        shape.rewind()
        shape.addPath(body)
        matrix.setRotate(pose.armL, 8f, ARM_PIVOT_Y)
        shape.addPath(armLeft, matrix)
        matrix.setRotate(pose.armR, 92f, ARM_PIVOT_Y)
        shape.addPath(armRight, matrix)
        drawNeon(canvas, shape, fill = true)

        matrix.setRotate(pose.antenna, WIDTH / 2f, 22f)
        antennaShape.rewind()
        antennaShape.addPath(antennae, matrix)
        drawNeon(canvas, antennaShape, fill = false)

        matrix.setScale(1f, pose.blink.coerceIn(0.08f, 1f), WIDTH / 2f, 36f)
        matrix.postTranslate(pose.look, 0f)
        eyeShape.rewind()
        eyeShape.addPath(eyes, matrix)
        canvas.drawPath(eyeShape, eyeGlowPaint)
        canvas.drawPath(eyeShape, eyeCorePaint)

        canvas.restoreToCount(save)
    }

    private fun drawNeon(canvas: Canvas, path: Path, fill: Boolean) {
        if (fill) canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, bloomPaint)
        canvas.drawPath(path, glowPaint)
        canvas.drawPath(path, tubePaint)
        canvas.drawPath(path, corePaint)
    }

    companion object {
        const val WIDTH = 100f
        const val HEIGHT = 116f
        private const val ARM_PIVOT_Y = 58.4f

        private fun strokePaint(width: Float, blur: Float) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                if (blur > 0f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            }

        private fun withAlpha(color: Int, alpha: Float) =
            (color and 0x00ffffff) or ((alpha * 255f).toInt().coerceIn(0, 255) shl 24)

        private fun blend(from: Int, to: Int, t: Float): Int {
            val r = Color.red(from) + (Color.red(to) - Color.red(from)) * t
            val g = Color.green(from) + (Color.green(to) - Color.green(from)) * t
            val b = Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t
            return Color.rgb(r.toInt(), g.toInt(), b.toInt())
        }
    }
}
