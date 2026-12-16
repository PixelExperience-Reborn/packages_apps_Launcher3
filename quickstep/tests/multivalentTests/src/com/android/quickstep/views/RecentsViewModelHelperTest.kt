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

package com.android.quickstep.views

import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.platform.test.flag.junit.SetFlagsRule
import android.view.Display.DEFAULT_DISPLAY
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.Flags
import com.android.quickstep.recents.data.FakeAppTimersRepository
import com.android.quickstep.recents.data.FakeTasksRepository
import com.android.quickstep.recents.domain.usecase.PreloadThumbnailUseCase
import com.android.quickstep.recents.domain.usecase.UpdateThumbnailCacheSizeUseCase
import com.android.quickstep.recents.viewmodel.RecentsViewData
import com.android.quickstep.recents.viewmodel.RecentsViewModel
import com.android.systemui.shared.recents.model.ThumbnailData
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

@RunWith(AndroidJUnit4::class)
class RecentsViewModelHelperTest {
    @get:Rule val setFlagsRule = SetFlagsRule()

    private val unconfinedTestDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(unconfinedTestDispatcher)
    private val preloadThumbnailUseCase = mock<PreloadThumbnailUseCase>()
    private val updateThumbnailCacheSizeUseCase = mock<UpdateThumbnailCacheSizeUseCase>()

    val systemUnderTest =
        RecentsViewModelHelper(
            recentsViewModel = mock(),
            recentsCoroutineScope = testScope,
            lightweightBackgroundDispatcher = unconfinedTestDispatcher,
            mainDispatcher = unconfinedTestDispatcher,
            preloadThumbnailUseCase = preloadThumbnailUseCase,
            updateThumbnailCacheSizeUseCase = updateThumbnailCacheSizeUseCase,
        )

    private val recentsViewModel =
        RecentsViewModel(
            FakeTasksRepository(),
            RecentsViewData(),
            FakeAppTimersRepository(),
            DEFAULT_DISPLAY,
        )

    private fun createHelper(backgroundDispatcher: CoroutineDispatcher) =
        RecentsViewModelHelper(
            recentsViewModel = recentsViewModel,
            recentsCoroutineScope = testScope,
            lightweightBackgroundDispatcher = backgroundDispatcher,
            mainDispatcher = unconfinedTestDispatcher,
            preloadThumbnailUseCase = preloadThumbnailUseCase,
            updateThumbnailCacheSizeUseCase = updateThumbnailCacheSizeUseCase,
        )

    @Test
    fun switchToScreenshot_finishes_whenTaskViewHasNoWindow() =
        testScope.runTest {
            var finished = false

            createHelper(unconfinedTestDispatcher).switchToScreenshot(mock<TaskView>(), null) {
                finished = true
            }
            runCurrent()

            assertThat(finished).isTrue()
        }

    @Test
    fun switchToScreenshot_finishesAfterTimeout_whenScreenshotStateIsPutBack() =
        testScope.runTest {
            var finished = false

            createHelper(StandardTestDispatcher(testScheduler))
                .switchToScreenshot(mock<TaskView>(), null) { finished = true }
            // The live tile state is put back before the wait starts.
            recentsViewModel.setRunningTaskShowScreenshot(false)
            advanceTimeBy(RecentsViewModelHelper.SCREENSHOT_UPDATE_TIMEOUT_MS - 1)
            runCurrent()

            assertThat(finished).isFalse()

            advanceTimeBy(2)
            runCurrent()

            assertThat(finished).isTrue()
        }

    @Test
    fun switchToScreenshot_finishesAfterTimeout_whenThumbnailNeverUpdates() =
        testScope.runTest {
            var finished = false
            recentsViewModel.updateVisibleTasks(listOf(1))

            createHelper(StandardTestDispatcher(testScheduler))
                .switchToScreenshot(
                    mock<TaskView>(),
                    mapOf(1 to ThumbnailData(snapshotId = 5L)),
                ) {
                    finished = true
                }
            advanceTimeBy(RecentsViewModelHelper.SCREENSHOT_UPDATE_TIMEOUT_MS - 1)
            runCurrent()

            assertThat(finished).isFalse()

            advanceTimeBy(2)
            runCurrent()

            assertThat(finished).isTrue()
        }

    @DisableFlags(Flags.FLAG_ENABLE_LOW_RES_THUMBNAIL_PRELOADING)
    @Test
    fun startPreloading_doesNothing_whenFlagOff() =
        testScope.runTest {
            systemUnderTest.startPreloading()

            verify(preloadThumbnailUseCase, never()).preloadThumbnails()
        }

    @EnableFlags(Flags.FLAG_ENABLE_LOW_RES_THUMBNAIL_PRELOADING)
    @Test
    fun startPreloading_preloads_whenFlagOn() =
        testScope.runTest {
            systemUnderTest.startPreloading()

            verify(preloadThumbnailUseCase).preloadThumbnails()
        }

    @EnableFlags(Flags.FLAG_ENABLE_LOW_RES_THUMBNAIL_PRELOADING)
    @Test
    fun updateCacheSizeAndPreload_updates_withPreloading() =
        testScope.runTest {
            systemUnderTest.updateCacheSizeAndPreload(shouldPreloadIfNeeded = true)

            verify(updateThumbnailCacheSizeUseCase).updateCacheSize(shouldPreloadIfNeeded = true)
        }

    @EnableFlags(Flags.FLAG_ENABLE_LOW_RES_THUMBNAIL_PRELOADING)
    @Test
    fun updateCacheSizeAndPreload_updates_noPreloading() =
        testScope.runTest {
            systemUnderTest.updateCacheSizeAndPreload(shouldPreloadIfNeeded = false)

            verify(updateThumbnailCacheSizeUseCase).updateCacheSize(shouldPreloadIfNeeded = false)
        }
}
