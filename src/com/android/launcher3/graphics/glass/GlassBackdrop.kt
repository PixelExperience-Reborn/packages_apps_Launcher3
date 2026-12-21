/*
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.graphics.glass

import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup

/**
 * What lies behind a frosted glass surface inside the launcher window.
 *
 * It is a recording of [container] in which every child is drawn through its own render node, so
 * later changes of those children (icons, widgets, task snapshots, their moves and fades) show
 * through the glass without a new recording. Only the children drawn below [surface] are
 * recorded: the surface itself, every child drawn above it and the [excluded] views are left out,
 * because a surface that drew itself, or another glass surface that draws it, would be its own
 * background.
 *
 * [record] must not run inside a draw pass of [container]. With [autoRefresh] the glass records
 * again, before a frame, when a child below the surface comes, goes or changes its visibility;
 * without it the recording stays as it was taken, which suits short-lived surfaces.
 *
 * Views are hidden for the moment of a recording. A view that has the focus would lose it, so no
 * recording is taken while one of them has it: the glass then shows only the window blur, and an
 * [autoRefresh] backdrop records as soon as the focus has moved on.
 */
class GlassBackdrop
@JvmOverloads
constructor(
    val container: ViewGroup,
    private val surface: View,
    val autoRefresh: Boolean = false,
    private val excluded: () -> Collection<View> = { emptyList() },
) {
    /** The recording, in the coordinates of [container]. */
    val node = RenderNode("GlassBackdrop")

    private val recordedChildren = ArrayList<View>()
    private val recordedVisible = ArrayList<Boolean>()
    private var recordedWidth = 0
    private var recordedHeight = 0
    private var recorded = false

    /** Whether there is a recording to draw. */
    val hasContent: Boolean
        get() = recorded && node.hasDisplayList()

    /** Records what lies behind the surface now. Returns whether it did. */
    fun record(): Boolean {
        val width = container.width
        val height = container.height
        if (width <= 0 || height <= 0 || !container.isAttachedToWindow) {
            release()
            return false
        }
        val excludedNow = excluded()
        val end = surfaceChildIndex().let { if (it >= 0) it else container.childCount }

        // Hide what must not show through the glass. A view that is not visible is skipped by the
        // recording, so its render node is not referenced and can't come back later.
        val hidden = ArrayList<View>()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if ((i >= end || child in excludedNow) && child.visibility == View.VISIBLE) {
                hidden.add(child)
            }
        }
        for (view in excludedNow) {
            if (view.parent !== container && view.visibility == View.VISIBLE) hidden.add(view)
        }
        if (hidden.any { it.hasFocus() }) return false
        hidden.forEach { it.visibility = View.INVISIBLE }
        try {
            val canvas = node.beginRecording(width, height)
            try {
                container.draw(canvas)
            } finally {
                node.endRecording()
            }
            node.setPosition(0, 0, width, height)
        } finally {
            hidden.forEach { it.visibility = View.VISIBLE }
        }

        recordedChildren.clear()
        recordedVisible.clear()
        for (i in 0 until end) {
            val child = container.getChildAt(i)
            if (child in excludedNow) continue
            recordedChildren.add(child)
            recordedVisible.add(child.visibility == View.VISIBLE)
        }
        recordedWidth = width
        recordedHeight = height
        recorded = true
        return true
    }

    /** Whether what lies behind the surface changed in a way the recording does not follow. */
    fun isStale(): Boolean {
        if (!recorded) return true
        if (container.width != recordedWidth || container.height != recordedHeight) return true
        val excludedNow = excluded()
        val end = surfaceChildIndex().let { if (it >= 0) it else container.childCount }
        var n = 0
        for (i in 0 until end) {
            val child = container.getChildAt(i)
            if (child in excludedNow) continue
            if (
                n >= recordedChildren.size ||
                    recordedChildren[n] !== child ||
                    recordedVisible[n] != (child.visibility == View.VISIBLE)
            ) {
                return true
            }
            n++
        }
        return n != recordedChildren.size
    }

    /** Drops the recording. */
    fun release() {
        if (node.hasDisplayList()) node.discardDisplayList()
        recordedChildren.clear()
        recordedVisible.clear()
        recorded = false
    }

    /** Index of the child of [container] that is or holds the surface, or -1. */
    private fun surfaceChildIndex(): Int {
        var view: View = surface
        while (true) {
            val parent = view.parent ?: return -1
            if (parent === container) return container.indexOfChild(view)
            view = parent as? View ?: return -1
        }
    }
}
