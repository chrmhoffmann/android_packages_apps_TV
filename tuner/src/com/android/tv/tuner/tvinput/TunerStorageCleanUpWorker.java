/*
 * Copyright (C) 2016 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.tv.tuner.tvinput;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.android.tv.common.BaseApplication;
import com.android.tv.common.recording.RecordingStorageStatusManager;
import com.android.tv.common.util.CommonUtils;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Periodically cleans up recorded program files which are not referenced from the database. Runs
 * on a WorkManager background thread.
 */
public class TunerStorageCleanUpWorker extends Worker {
    private static final String TAG = "TunerStorageCleanUp";

    private static final String[] mProjection = {
        TvContract.RecordedPrograms.COLUMN_PACKAGE_NAME,
        TvContract.RecordedPrograms.COLUMN_RECORDING_DATA_URI
    };
    private static final long ELAPSED_MILLIS_TO_DELETE = TimeUnit.DAYS.toMillis(1);

    private final Context mContext;
    private final ContentResolver mContentResolver;

    public TunerStorageCleanUpWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        mContext = context.getApplicationContext();
        mContentResolver = mContext.getContentResolver();
    }

    @NonNull
    @Override
    public Result doWork() {
        if (mContext.getSystemService(Context.TV_INPUT_SERVICE) == null) {
            Log.wtf(TAG, "Stopping because device does not have a TvInputManager");
            return Result.failure();
        }
        cleanUp(BaseApplication.getSingletons(mContext).getRecordingStorageStatusManager());
        return Result.success();
    }

    private Set<String> getRecordedProgramsDirs() {
        try (Cursor c =
                mContentResolver.query(
                        TvContract.RecordedPrograms.CONTENT_URI,
                        mProjection,
                        null,
                        null,
                        null)) {
            if (c == null) {
                return null;
            }
            Set<String> recordedProgramDirs = new HashSet<>();
            while (c.moveToNext()) {
                String packageName = c.getString(0);
                String dataUriString = c.getString(1);
                if (dataUriString == null) {
                    continue;
                }
                Uri dataUri = Uri.parse(dataUriString);
                boolean isOwnPackage = mContext.getPackageName().equals(packageName);
                if ((!isOwnPackage && !CommonUtils.isInBundledPackageSet(packageName))
                        || dataUri == null
                        || dataUri.getPath() == null
                        || !ContentResolver.SCHEME_FILE.equals(dataUri.getScheme())) {
                    continue;
                }
                File recordedProgramDir = new File(dataUri.getPath());
                try {
                    recordedProgramDirs.add(recordedProgramDir.getCanonicalPath());
                } catch (IOException | SecurityException e) {
                }
            }
            return recordedProgramDirs;
        }
    }

    private void cleanUp(RecordingStorageStatusManager dvrStorageStatusManager) {
        List<File> dvrRecordingDirs =
                dvrStorageStatusManager.getAllRecordingRootDataDirectories();
        if (dvrRecordingDirs.isEmpty()) {
            return;
        }
        Set<String> recordedProgramDirs = getRecordedProgramsDirs();
        if (recordedProgramDirs == null) {
            return;
        }
        for (File dvrRecordingDir : dvrRecordingDirs) {
            if (dvrRecordingDir == null || !dvrRecordingDir.isDirectory()) {
                continue;
            }
            File[] files = dvrRecordingDir.listFiles();
            if (files == null || files.length == 0) {
                continue;
            }
            for (File recordingDir : files) {
                try {
                    if (!recordedProgramDirs.contains(recordingDir.getCanonicalPath())) {
                        long lastModified = recordingDir.lastModified();
                        long now = System.currentTimeMillis();
                        if (lastModified != 0 && lastModified < now - ELAPSED_MILLIS_TO_DELETE) {
                            // To prevent current recordings from being deleted,
                            // deletes recordings which was not modified for long enough time.
                            if (!CommonUtils.deleteDirOrFile(recordingDir)) {
                                Log.w(TAG, "Unable to delete recording data at " + recordingDir);
                            }
                        }
                    }
                } catch (IOException | SecurityException e) {
                    // would not happen
                }
            }
        }
    }
}
