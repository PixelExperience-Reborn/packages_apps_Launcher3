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

package com.android.launcher3.qsb

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Starts the intent it is given for a result, and finishes once the result comes back.
 *
 * An activity learns which app started it ([Activity.getCallingPackage]) only when it is started
 * for a result, and the exported Lens activity of the Google app closes at once without it. The
 * home task holds the home activity alone, so the search bars do not start it for a result
 * themselves: this activity does, in a task of its own. It draws nothing, and finishing it leaves
 * in place whatever the started activity opened.
 */
class StartForResultActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Recreated while the started activity is shown; its result still comes here.
            return
        }
        @Suppress("DEPRECATION") // getParcelableExtra(String, Class) needs API 33
        val target = intent.getParcelableExtra<Intent>(EXTRA_TARGET)
        if (target == null) {
            finish()
            return
        }
        try {
            startActivityForResult(target, REQUEST_CODE)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Unable to start $target", e)
            finish()
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to start $target", e)
            finish()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        finish()
    }

    companion object {
        private const val TAG = "StartForResultActivity"
        private const val EXTRA_TARGET = "com.android.launcher3.qsb.extra.TARGET"
        private const val REQUEST_CODE = 1

        /**
         * The intent of this activity that starts [target] for a result. The target never asks
         * for a new task: an activity started in a new task gets no calling package.
         */
        @JvmStatic
        fun intentFor(context: Context, target: Intent): Intent {
            // Intent.removeFlags returns nothing, unlike addFlags and setFlags.
            val forResult = Intent(target).apply { removeFlags(NEW_TASK_FLAGS) }
            return Intent(context, StartForResultActivity::class.java)
                .putExtra(EXTRA_TARGET, forResult)
        }

        private const val NEW_TASK_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_NEW_DOCUMENT
    }
}
