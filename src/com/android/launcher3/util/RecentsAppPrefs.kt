/*
 * Copyright (C) 2026 The MistOS Project
 * Copyright (C) 2026 The PixelExperience-Reborn Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util

import android.content.Context
import android.util.Log
import com.android.launcher3.ConstantItem
import com.android.launcher3.LauncherPrefs

/**
 * Per-app choices for Recents, kept in [LauncherPrefs] as "userId:packageName". The Android user is
 * part of the key, so the same app in the personal and the work profile is chosen separately.
 */
object RecentsAppPrefs {
    private const val TAG = "RecentsAppPrefs"
    private val mutationLock = Any()

    @JvmStatic fun appKey(packageName: String, userId: Int): String = "$userId:$packageName"

    /** The chosen apps, or none while the credential encrypted storage is still locked. */
    @JvmStatic
    fun read(context: Context, item: ConstantItem<Set<String>>): Set<String> =
        try {
            LauncherPrefs.get(context).get(item)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "${item.sharedPrefKey} isn't readable before the user is unlocked", e)
            emptySet()
        }

    @JvmStatic
    fun contains(
        context: Context,
        item: ConstantItem<Set<String>>,
        packageName: String?,
        userId: Int,
    ): Boolean =
        packageName != null &&
            packageName.isNotEmpty() &&
            read(context, item).contains(appKey(packageName, userId))

    /** Adds or removes the app. Returns whether the stored choice changed. */
    @JvmStatic
    fun set(
        context: Context,
        item: ConstantItem<Set<String>>,
        packageName: String,
        userId: Int,
        chosen: Boolean,
    ): Boolean =
        synchronized(mutationLock) {
            // Never change the Set that SharedPreferences returns in place.
            val apps = read(context, item).toMutableSet()
            val key = appKey(packageName, userId)
            val changed = if (chosen) apps.add(key) else apps.remove(key)
            if (changed) {
                LauncherPrefs.get(context).put(item, apps.toSet())
            }
            changed
        }
}

/** Apps whose cards in Recents are blurred. The apps themselves are never affected. */
object RecentsPrivacyPrefs {
    @JvmStatic
    fun isProtected(context: Context, packageName: String?, userId: Int): Boolean =
        RecentsAppPrefs.contains(
            context,
            LauncherPrefs.RECENTS_PRIVACY_APPS,
            packageName,
            userId,
        )

    @JvmStatic
    fun setProtected(context: Context, packageName: String, userId: Int, enabled: Boolean) =
        RecentsAppPrefs.set(
            context,
            LauncherPrefs.RECENTS_PRIVACY_APPS,
            packageName,
            userId,
            enabled,
        )
}
