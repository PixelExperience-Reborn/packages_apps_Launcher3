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

import android.content.ContentValues
import android.content.Context
import android.os.Process
import androidx.annotation.WorkerThread
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.WorkspaceLayoutManager.FIRST_SCREEN_ID
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.logging.FileLog
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.GridOccupancy

/**
 * Keeps the clock pinned in the database of the home screen, before the workspace is loaded.
 *
 * The clock lies on the first page, across the whole width of the grid, one or two rows high, at
 * the top unless it was made shorter from its top edge. It is added when it is missing (the first
 * start, a new grid, a restore), put back when it is anywhere else, and the items lying where it
 * goes are moved to the first free cells of the first page, else of the next pages, else of a new
 * page. Nothing is written when everything is already in place.
 *
 * The clock is on unless it is turned off in the settings of the home screen: turned off, it is
 * taken away from the home screen; turned on again, it is put back at the top.
 */
object DepthClockPlacement {

    private const val TAG = "DepthClockPlacement"

    private val PROJECTION =
        arrayOf(
            Favorites._ID,
            Favorites.CONTAINER,
            Favorites.SCREEN,
            Favorites.CELLX,
            Favorites.CELLY,
            Favorites.SPANX,
            Favorites.SPANY,
            Favorites.ITEM_TYPE,
            Favorites.APPWIDGET_ID,
            Favorites.APPWIDGET_PROVIDER,
            Favorites.RESTORED,
            Favorites.PROFILE_ID,
        )

    private class Row(
        val id: Int,
        val container: Int,
        val screen: Int,
        val cellX: Int,
        val cellY: Int,
        val spanX: Int,
        val spanY: Int,
        val itemType: Int,
        val appWidgetId: Int,
        val provider: String?,
        val restored: Int,
        val profileId: Long,
    )

    /**
     * Pins the clock in the database of [db] when it is [enabled], else takes it away, when [db] is
     * the database of the current grid of [idp]. The grid previews load other databases, which are
     * left untouched.
     */
    @JvmStatic
    @WorkerThread
    fun ensurePlaced(
        context: Context,
        db: ModelDbController,
        idp: InvariantDeviceProfile,
        enabled: Boolean,
    ) {
        try {
            place(context, db, idp, enabled)
        } catch (e: Exception) {
            // The workspace still loads; the clock is placed again on the next load
            FileLog.e(TAG, "Failed to place the clock", e)
        }
    }

    private fun place(
        context: Context,
        db: ModelDbController,
        idp: InvariantDeviceProfile,
        enabled: Boolean,
    ) {
        val columns = idp.numColumns
        val rows = idp.numRows
        if (columns < 1 || rows < DepthClockWidget.MIN_SPAN_Y) return
        val provider = DepthClockWidget.COMPONENT.flattenToString()

        val desktop = ArrayList<Row>()
        val clocks = ArrayList<Row>()
        db.query(
                PROJECTION,
                "${Favorites.CONTAINER} = ? OR ${Favorites.APPWIDGET_PROVIDER} = ?",
                arrayOf(Favorites.CONTAINER_DESKTOP.toString(), provider),
                "${Favorites._ID} ASC",
            )
            .use { c ->
                if (c.extras?.getString(ModelDbController.EXTRA_DB_NAME) != idp.dbFile) return
                val iId = c.getColumnIndexOrThrow(Favorites._ID)
                val iContainer = c.getColumnIndexOrThrow(Favorites.CONTAINER)
                val iScreen = c.getColumnIndexOrThrow(Favorites.SCREEN)
                val iCellX = c.getColumnIndexOrThrow(Favorites.CELLX)
                val iCellY = c.getColumnIndexOrThrow(Favorites.CELLY)
                val iSpanX = c.getColumnIndexOrThrow(Favorites.SPANX)
                val iSpanY = c.getColumnIndexOrThrow(Favorites.SPANY)
                val iType = c.getColumnIndexOrThrow(Favorites.ITEM_TYPE)
                val iWidgetId = c.getColumnIndexOrThrow(Favorites.APPWIDGET_ID)
                val iProvider = c.getColumnIndexOrThrow(Favorites.APPWIDGET_PROVIDER)
                val iRestored = c.getColumnIndexOrThrow(Favorites.RESTORED)
                val iProfile = c.getColumnIndexOrThrow(Favorites.PROFILE_ID)
                while (c.moveToNext()) {
                    val row =
                        Row(
                            id = c.getInt(iId),
                            container = c.getInt(iContainer),
                            screen = c.getInt(iScreen),
                            cellX = c.getInt(iCellX),
                            cellY = c.getInt(iCellY),
                            spanX = c.getInt(iSpanX),
                            spanY = c.getInt(iSpanY),
                            itemType = c.getInt(iType),
                            appWidgetId = c.getInt(iWidgetId),
                            provider = c.getString(iProvider),
                            restored = c.getInt(iRestored),
                            profileId = c.getLong(iProfile),
                        )
                    if (row.provider == provider) clocks.add(row) else desktop.add(row)
                }
            }

        if (!enabled) {
            if (clocks.isEmpty()) return
            db.newTransaction().use { transaction ->
                clocks.forEach { db.delete("${Favorites._ID} = ?", arrayOf(it.id.toString())) }
                transaction.commit()
            }
            FileLog.d(TAG, "Clock turned off, removed ${clocks.size}")
            return
        }

        // One clock only: the one on the first page if there is one
        val clock =
            clocks.firstOrNull {
                it.container == Favorites.CONTAINER_DESKTOP && it.screen == FIRST_SCREEN_ID
            } ?: clocks.firstOrNull()

        val spanY =
            (clock?.spanY ?: DepthClockWidget.DEFAULT_SPAN_Y)
                .coerceIn(DepthClockWidget.MIN_SPAN_Y, DepthClockWidget.MAX_SPAN_Y)
                .coerceAtMost(rows)
        // Always the top row of the first page
        val cellY = 0

        // The items lying where the clock goes, top to bottom
        val inTheWay =
            desktop
                .filter {
                    it.screen == FIRST_SCREEN_ID &&
                        it.cellY < cellY + spanY &&
                        it.cellY + it.spanY > cellY &&
                        it.cellX < columns &&
                        it.cellX + it.spanX > 0
                }
                .sortedWith(compareBy({ it.cellY }, { it.cellX }))

        val appWidgetId = context.appComponent.customWidgetManager.allocateCustomAppWidgetId(
            DepthClockWidget.COMPONENT
        )
        val profileId = db.getSerialNumberForUser(Process.myUserHandle())
        val clockInPlace =
            clocks.size == 1 &&
                clock!!.container == Favorites.CONTAINER_DESKTOP &&
                clock.screen == FIRST_SCREEN_ID &&
                clock.cellX == 0 &&
                clock.cellY == cellY &&
                clock.spanX == columns &&
                clock.spanY == spanY &&
                clock.itemType == Favorites.ITEM_TYPE_APPWIDGET &&
                clock.appWidgetId == appWidgetId &&
                clock.restored == LauncherAppWidgetInfo.RESTORE_COMPLETED &&
                clock.profileId == profileId
        if (clockInPlace && inTheWay.isEmpty()) return

        db.newTransaction().use { transaction ->
            // Extra clocks, from a restore or an older grid
            clocks
                .filter { it !== clock }
                .forEach { db.delete("${Favorites._ID} = ?", arrayOf(it.id.toString())) }

            if (inTheWay.isNotEmpty()) {
                moveAway(db, desktop, inTheWay, columns, rows, cellY, spanY)
            }

            val values =
                ContentValues().apply {
                    put(Favorites.CONTAINER, Favorites.CONTAINER_DESKTOP)
                    put(Favorites.SCREEN, FIRST_SCREEN_ID)
                    put(Favorites.CELLX, 0)
                    put(Favorites.CELLY, cellY)
                    put(Favorites.SPANX, columns)
                    put(Favorites.SPANY, spanY)
                    put(Favorites.ITEM_TYPE, Favorites.ITEM_TYPE_APPWIDGET)
                    put(Favorites.APPWIDGET_PROVIDER, provider)
                    put(Favorites.APPWIDGET_ID, appWidgetId)
                    put(Favorites.RESTORED, LauncherAppWidgetInfo.RESTORE_COMPLETED)
                    put(Favorites.PROFILE_ID, profileId)
                }
            if (clock == null) {
                values.put(Favorites._ID, db.generateNewItemId())
                db.insert(values)
            } else {
                db.update(values, "${Favorites._ID} = ?", arrayOf(clock.id.toString()))
            }
            transaction.commit()
        }
        FileLog.d(
            TAG,
            "Clock placed at row $cellY, ${columns}x$spanY, moved ${inTheWay.size} items" +
                (if (clock == null) ", added" else ""),
        )
    }

    /** Moves [inTheWay] to the first free cells of the first page, then of the next pages */
    private fun moveAway(
        db: ModelDbController,
        desktop: List<Row>,
        inTheWay: List<Row>,
        columns: Int,
        rows: Int,
        clockY: Int,
        clockSpanY: Int,
    ) {
        val moving = inTheWay.mapTo(HashSet()) { it.id }
        val pages = sortedMapOf<Int, GridOccupancy>()
        fun page(screen: Int) = pages.getOrPut(screen) { GridOccupancy(columns, rows) }
        page(FIRST_SCREEN_ID).markCells(0, clockY, columns, clockSpanY, true)
        desktop
            .filter { it.id !in moving && it.screen >= 0 }
            .forEach { page(it.screen).markCells(it.cellX, it.cellY, it.spanX, it.spanY, true) }

        val cell = IntArray(2)
        for (item in inTheWay) {
            val spanX = item.spanX.coerceIn(1, columns)
            val spanY = item.spanY.coerceIn(1, rows)
            var screen = pages.entries.firstOrNull { it.value.findVacantCell(cell, spanX, spanY) }?.key
            if (screen == null) {
                screen = maxOf(pages.lastKey(), FIRST_SCREEN_ID) + 1
                cell[0] = 0
                cell[1] = 0
            }
            page(screen).markCells(cell[0], cell[1], spanX, spanY, true)
            db.update(
                ContentValues().apply {
                    put(Favorites.SCREEN, screen)
                    put(Favorites.CELLX, cell[0])
                    put(Favorites.CELLY, cell[1])
                },
                "${Favorites._ID} = ?",
                arrayOf(item.id.toString()),
            )
            FileLog.d(TAG, "Item ${item.id} moved for the clock to page $screen, ${cell[0]},${cell[1]}")
        }
    }
}
