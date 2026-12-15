/*
 * Copyright (C) 2026 The MistOS Project
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import android.content.Context
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.util.RecentsAppPrefs
import com.android.quickstep.views.DesktopTaskView
import com.android.quickstep.views.TaskView
import com.android.systemui.shared.recents.model.Task

/**
 * Apps the user locked in Recents. This is NOT Android's screen pinning (lock task mode): a locked
 * app keeps its card when Recents is cleared and its card can't be swiped away until it is
 * unlocked. It doesn't keep the process alive against the system's memory management.
 *
 * Locks are stored by Android user and package rather than by task id, since task ids change every
 * time the app is started again. Desktop windows aren't covered: a desk is closed as a whole.
 */
object PinnedTaskRepository {

    private fun packageOf(task: Task?): String? {
        if (task == null || task.key.id < 0) return null
        return task.key.baseIntent.component?.packageName
            ?: task.topComponent?.packageName
            ?: task.key.baseIntent.`package`
    }

    @JvmStatic fun canPin(task: Task?): Boolean = packageOf(task) != null

    @JvmStatic
    fun hasPinnedApps(context: Context): Boolean =
        RecentsAppPrefs.read(context, LauncherPrefs.RECENTS_LOCKED_APPS).isNotEmpty()

    @JvmStatic
    fun isPinned(context: Context, task: Task?): Boolean {
        val packageName = packageOf(task) ?: return false
        return RecentsAppPrefs.contains(
            context,
            LauncherPrefs.RECENTS_LOCKED_APPS,
            packageName,
            task!!.key.userId,
        )
    }

    /** Whether the card can't be dismissed: one of its apps is locked. */
    @JvmStatic
    fun isTaskViewPinned(context: Context, taskView: TaskView?): Boolean =
        taskView != null &&
            taskView !is DesktopTaskView &&
            taskView.taskContainers.any { isPinned(context, it.task) }

    /** Locks or unlocks the app of [task]. Returns false if the task has no app to lock. */
    @JvmStatic
    fun setPinned(context: Context, task: Task?, pinned: Boolean): Boolean {
        val packageName = packageOf(task) ?: return false
        RecentsAppPrefs.set(
            context,
            LauncherPrefs.RECENTS_LOCKED_APPS,
            packageName,
            task!!.key.userId,
            pinned,
        )
        return true
    }
}
