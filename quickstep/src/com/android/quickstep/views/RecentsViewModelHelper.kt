/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.quickstep.views

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.android.launcher3.Flags.enableLowResThumbnailPreloading
import com.android.launcher3.concurrent.annotations.LightweightBackground
import com.android.launcher3.concurrent.annotations.LightweightBackgroundPriority
import com.android.launcher3.concurrent.annotations.Ui
import com.android.quickstep.ViewUtils
import com.android.quickstep.recents.domain.usecase.PreloadThumbnailUseCase
import com.android.quickstep.recents.domain.usecase.UpdateThumbnailCacheSizeUseCase
import com.android.quickstep.recents.viewmodel.RecentsViewModel
import com.android.systemui.shared.recents.model.ThumbnailData
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Helper for [RecentsView] to interact with the [RecentsViewModel]. */
class RecentsViewModelHelper
@Inject
constructor(
    private val recentsViewModel: RecentsViewModel,
    private val recentsCoroutineScope: CoroutineScope,
    @LightweightBackground(LightweightBackgroundPriority.UI)
    private val lightweightBackgroundDispatcher: CoroutineDispatcher,
    @Ui private val mainDispatcher: CoroutineDispatcher,
    private val preloadThumbnailUseCase: PreloadThumbnailUseCase,
    private val updateThumbnailCacheSizeUseCase: UpdateThumbnailCacheSizeUseCase,
) {
    fun onDestroy() {
        recentsCoroutineScope.cancel("RecentsView is being destroyed")
    }

    fun switchToScreenshot(
        taskView: TaskView,
        updatedThumbnails: Map<Int, ThumbnailData>?,
        onFinishRunnable: Runnable,
    ) {
        // Update recentsViewModel and apply the thumbnailOverride ASAP, before waiting inside
        // viewAttachedScope.
        recentsViewModel.setRunningTaskShowScreenshot(true)
        recentsCoroutineScope.launch(lightweightBackgroundDispatcher) {
            // Callers finish the recents animation in onFinishRunnable. Waiting for the screenshot
            // only avoids a flash of the old thumbnail, so it must not block the finish: if the
            // screenshot or its thumbnail never shows up, the app window would stay on top.
            val screenshotShown =
                withTimeoutOrNull(SCREENSHOT_UPDATE_TIMEOUT_MS) {
                    recentsViewModel.waitForRunningTaskShowScreenshotToUpdate()
                    recentsViewModel.waitForThumbnailsToUpdate(updatedThumbnails)
                }
            if (screenshotShown == null) {
                Log.w(TAG, "switchToScreenshot: screenshot not shown in time, finishing anyway")
            }
            withContext(mainDispatcher) {
                val posted =
                    taskView.viewRootImpl != null &&
                        ViewUtils.postFrameDrawn(taskView, onFinishRunnable)
                if (!posted) {
                    // The task view has no window to draw a frame in.
                    onFinishRunnable.run()
                }
            }
        }
    }

    fun startPreloading() {
        if (!enableLowResThumbnailPreloading()) return

        recentsCoroutineScope.launch(lightweightBackgroundDispatcher) {
            preloadThumbnailUseCase.preloadThumbnails()
        }
    }

    fun updateCacheSizeAndPreload(shouldPreloadIfNeeded: Boolean) {
        updateThumbnailCacheSizeUseCase.updateCacheSize(shouldPreloadIfNeeded)
    }

    companion object {
        private const val TAG = "RecentsViewModelHelper"

        /** How long the recents animation may wait for the running task screenshot to show. */
        @VisibleForTesting const val SCREENSHOT_UPDATE_TIMEOUT_MS = 500L
    }
}
