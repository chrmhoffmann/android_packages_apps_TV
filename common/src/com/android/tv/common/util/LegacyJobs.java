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

package com.android.tv.common.util;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.util.Log;

/** Cleans up JobScheduler jobs left over from before the move to WorkManager. */
public final class LegacyJobs {
    private static final String TAG = "LegacyJobs";

    /**
     * Cancels the pending job {@code jobId} if it still targets {@code serviceClassName}. Jobs with
     * the same ID owned by WorkManager are left alone.
     */
    public static void cancel(Context context, int jobId, String serviceClassName) {
        JobScheduler jobScheduler = context.getSystemService(JobScheduler.class);
        if (jobScheduler == null) {
            return;
        }
        JobInfo job = jobScheduler.getPendingJob(jobId);
        if (job != null
                && job.getService() != null
                && serviceClassName.equals(job.getService().getClassName())) {
            jobScheduler.cancel(jobId);
            Log.i(TAG, "Canceled legacy job " + jobId + " for " + serviceClassName);
        }
    }

    private LegacyJobs() {}
}
