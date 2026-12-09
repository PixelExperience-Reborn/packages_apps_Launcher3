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

import android.app.Activity
import android.app.Application.ActivityLifecycleCallbacks
import android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID
import android.content.Context
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.android.launcher3.AppWidgetResizeFrame
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.PagedView.PageSwitchListener
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.statemanager.StateManager.StateListener
import com.android.launcher3.touch.CustomActionsListener
import com.android.launcher3.touch.CustomActionsListener.Companion.ACTION_LAUNCH
import com.android.launcher3.touch.CustomActionsListener.Companion.ACTION_POPUP_MENU
import com.android.launcher3.touch.CustomActionsListener.Companion.ACTION_START_DRAG
import com.android.launcher3.touch.ItemLongClickListener
import com.android.launcher3.util.ApiWrapper
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo

/**
 * Holds the [DepthClockView] on the home screen and keeps the clock pinned: a long press only
 * shows the frame that makes it one or two rows high, it never starts a drag (so it can not be
 * moved or dropped on "Remove"), and the other items can not push it away.
 *
 * While the page of the clock is shown on the home screen, the clock of the status bar is hidden,
 * as on MIUI; it comes back as soon as anything else is shown: an app, all apps, recents, another
 * page, the lock screen, a window on top of the home screen. The notification shade shows the
 * time in its own header, which does not follow the status bar flags.
 */
class DepthClockHostView(context: Context, info: LauncherAppWidgetProviderInfo) :
    LauncherAppWidgetHostView(context) {

    private val clock = DepthClockView(context)

    /** Null in the previews of the home screen, where the clock is drawn still */
    private val launcher: Launcher? = mActivityContext as? Launcher

    private var isVisibleOnScreen = false
    private var isLauncherResumed = false
    private var isTopResumed = false
    private var isHomeState = false
    private var isOnCurrentPage = false
    private var isShownOnHome = false
    private var listening = false

    private val stateListener =
        object : StateListener<LauncherState> {
            override fun onStateTransitionStart(toState: LauncherState) {
                // Leaving the home screen shows the status bar clock right away; coming back
                // hides it once the home screen is in place
                if (!isHome(toState)) {
                    isHomeState = false
                    updateShownOnHome()
                }
            }

            override fun onStateTransitionComplete(finalState: LauncherState) {
                isHomeState = isHome(finalState)
                updateShownOnHome()
            }
        }

    private val pageListener = PageSwitchListener {
        isOnCurrentPage = isOnCurrentPage()
        updateShownOnHome()
    }

    /** Another activity on top of the home screen: a bubble, a window, a picture in picture */
    private val topResumedCallback = Runnable {
        isTopResumed = launcher?.isTopResumedActivity() == true
        updateShownOnHome()
    }

    private val lifecycleCallbacks =
        object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                isLauncherResumed = true
                updateShownOnHome()
            }

            override fun onActivityPaused(activity: Activity) {
                isLauncherResumed = false
                updateShownOnHome()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

            override fun onActivityStarted(activity: Activity) {}

            override fun onActivityStopped(activity: Activity) {}

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

            override fun onActivityDestroyed(activity: Activity) {}
        }

    init {
        // Not a widget of the AppWidgetService: no id, nothing to bind
        setAppWidget(INVALID_APPWIDGET_ID, info)
        setPadding(0, 0, 0, 0)
        // The robot jumps above the bounds of the clock
        clipToOutline = false
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(
            clock,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        clock.onTimeDescriptionChanged = { description ->
            contentDescription = context.getString(R.string.depth_clock_description, description)
        }
        // The click of accessibility services pokes the robot, as a tap does
        setOnClickListener { clock.poke() }
        // Mouse and trackpad gestures: a tap pokes the robot, the menu and the drag show the
        // resize frame
        customActionsListener =
            object : CustomActionsListener {
                override fun performActions(view: View, actionMask: Int) {
                    when {
                        actionMask and (ACTION_POPUP_MENU or ACTION_START_DRAG) != 0 ->
                            performLongClick()
                        actionMask and ACTION_LAUNCH != 0 -> clock.poke()
                    }
                }
            }
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams?) {
        // Pinned: the reorder of the other items never moves the clock
        (params as? CellLayoutLayoutParams)?.canReorder = false
        super.setLayoutParams(params)
    }

    /**
     * The long press shows the resize frame only: the clock is never dragged, so it can not be
     * moved, dropped on another page or removed.
     */
    override fun performLongClick(): Boolean {
        val launcher = launcher ?: return false
        val cellLayout = parent?.parent as? CellLayout ?: return false
        if (!ItemLongClickListener.canStartDrag(launcher)) return false
        if (!launcher.isInState(LauncherState.NORMAL) && !launcher.isInState(LauncherState.EDIT_MODE)) {
            return false
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        AppWidgetResizeFrame.showForWidget(this, cellLayout)
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (layoutParams as? CellLayoutLayoutParams)?.canReorder = false
        val launcher = launcher ?: return
        launcher.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        launcher.addTopResumedChangedCallback(topResumedCallback)
        launcher.stateManager.addStateListener(stateListener)
        launcher.workspace.addPageSwitchListener(pageListener)
        listening = true
        isLauncherResumed = launcher.hasBeenResumed()
        isTopResumed = launcher.isTopResumedActivity()
        isHomeState = isHome(launcher.stateManager.state)
        isOnCurrentPage = isOnCurrentPage()
        updateShownOnHome()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        val launcher = launcher ?: return
        if (listening) {
            launcher.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
            launcher.removeTopResumedChangedCallback(topResumedCallback)
            launcher.stateManager.removeStateListener(stateListener)
            launcher.workspace.removePageSwitchListener(pageListener)
            listening = false
        }
        updateShownOnHome()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        isVisibleOnScreen = isVisible
        updateShownOnHome()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Room above the clock, inside the page that clips it, for the jumps of the robot
        var room = 0
        var view: View = this
        while (true) {
            room += view.top
            val parent = view.parent
            if (parent !is View || parent is CellLayout) break
            view = parent
        }
        clock.setRoomAbove(room)
    }

    private fun isOnCurrentPage(): Boolean {
        val launcher = launcher ?: return false
        val cellLayout = parent?.parent as? CellLayout ?: return false
        val workspace = launcher.workspace
        return workspace.indexOfChild(cellLayout) == workspace.currentPage
    }

    private fun updateShownOnHome() {
        val shown =
            listening &&
                isAttachedToWindow &&
                isVisibleOnScreen &&
                isLauncherResumed &&
                isTopResumed &&
                isHomeState &&
                isOnCurrentPage
        if (shown == isShownOnHome) return
        isShownOnHome = shown
        ApiWrapper.INSTANCE.get(context).setStatusBarClockHidden(this, shown)
        clock.setActive(shown)
    }

    private companion object {

        /** The states in which the home screen, so the clock, is shown */
        fun isHome(state: LauncherState): Boolean =
            state == LauncherState.NORMAL ||
                state == LauncherState.SPRING_LOADED ||
                state == LauncherState.EDIT_MODE ||
                state == LauncherState.HINT_STATE ||
                state == LauncherState.HINT_STATE_TWO_BUTTON
    }
}
