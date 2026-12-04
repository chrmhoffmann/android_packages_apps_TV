/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.tv.tuner.tvinput;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaFormat;
import android.media.tv.TvContract;
import android.media.tv.TvContract.RecordedPrograms;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import com.android.tv.common.BaseApplication;
import com.android.tv.common.data.RecordedProgramState;
import com.android.tv.tuner.player.buffer.BufferManager;
import com.android.tv.tuner.player.buffer.DvrStorageManager;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gives recordings that were cut off their real length.
 *
 * <p>A recording writes its length into its meta files and the TV provider only when it stops.
 * If the process dies first (killed, updated, power lost), the meta files keep the length 0 they
 * were created with and the provider keeps the scheduled length. The index files are appended
 * while recording, so their last entry tells how far the recording got.
 *
 * <p>Recordings run in the tuner service's process, so any recording not started in the current
 * process (registered via {@link #registerSessionRecording}) is no longer running and can be
 * repaired.
 */
final class InterruptedRecordingRepairer {
    private static final String TAG = "InterruptedRecording";
    private static final long MAX_DURATION_ERROR_MS = 2000;
    private static final String COLUMN_STATE = "state";
    private static final Set<File> sSessionRecordings = ConcurrentHashMap.newKeySet();

    private InterruptedRecordingRepairer() {}

    /** Marks {@code recordingDir} as started in the current process so repair skips it. */
    static void registerSessionRecording(File recordingDir) {
        sSessionRecordings.add(recordingDir);
    }

    /** Repairs, on a background thread, recordings not started in the current process. */
    static void start(Context context) {
        Context appContext = context.getApplicationContext();
        new Thread(() -> repairAll(appContext), TAG).start();
    }

    private static void repairAll(Context context) {
        boolean hasState = hasStateColumn(context);
        List<File> rootDirs =
                BaseApplication.getSingletons(context)
                        .getRecordingStorageStatusManager()
                        .getAllRecordingRootDataDirectories();
        for (File rootDir : rootDirs) {
            File[] recordingDirs = rootDir == null ? null : rootDir.listFiles();
            if (recordingDirs == null) {
                continue;
            }
            for (File recordingDir : recordingDirs) {
                long startMs = getRecordingStartMs(recordingDir);
                if (startMs > 0 && !sSessionRecordings.contains(recordingDir)) {
                    try {
                        repair(context, recordingDir, startMs, hasState);
                    } catch (IOException | RuntimeException e) {
                        Log.w(TAG, "Failed to repair " + recordingDir, e);
                    }
                    // Also covers recordings made before pictures were.
                    RecordingThumbnails.ensure(context, recordingDir);
                }
            }
        }
    }

    /** Returns when the recording started, from its directory name, or 0 if not a recording. */
    private static long getRecordingStartMs(File recordingDir) {
        // TunerRecordingSessionWorker names it "<start time in ms>_<random>", both in hex.
        String name = recordingDir.getName();
        int separator = name.indexOf('_');
        if (!recordingDir.isDirectory() || separator <= 0) {
            return 0;
        }
        try {
            return Long.parseLong(name.substring(0, separator), 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void repair(Context context, File recordingDir, long startMs, boolean hasState)
            throws IOException {
        DvrStorageManager storage = new DvrStorageManager(recordingDir, false);
        List<BufferManager.TrackFormat> audios = storage.readTrackInfoFiles(true);
        List<BufferManager.TrackFormat> videos = storage.readTrackInfoFiles(false);
        long durationUs = Math.max(getDurationUs(audios), getDurationUs(videos));
        if (durationUs < 0) {
            // No tracks: nothing to go by.
            return;
        }
        if (durationUs == 0) {
            durationUs =
                    Math.max(getLastIndexedUs(storage, audios), getLastIndexedUs(storage, videos));
            if (durationUs <= 0) {
                return;
            }
            setDurationUs(audios, durationUs);
            setDurationUs(videos, durationUs);
            if (!audios.isEmpty()) {
                storage.writeTrackInfoFiles(audios, true);
            }
            if (!videos.isEmpty()) {
                storage.writeTrackInfoFiles(videos, false);
            }
            Log.i(TAG, "Set the length of " + recordingDir.getName() + " to "
                    + durationUs / 1000 + " ms");
        }
        updateRecordedProgram(context, recordingDir, startMs, durationUs / 1000, hasState);
    }

    /**
     * Sets the length of the recording's program in the TV provider, if it is off. It is also off
     * for a recording released without being stopped, which writes its meta files but not this.
     */
    private static void updateRecordedProgram(
            Context context, File recordingDir, long startMs, long durationMs, boolean hasState) {
        String selection = RecordedPrograms.COLUMN_RECORDING_DATA_URI + "=?";
        String[] selectionArgs = {Uri.fromFile(recordingDir).toString()};
        String[] projection =
                hasState
                        ? new String[] {
                            RecordedPrograms.COLUMN_RECORDING_DURATION_MILLIS,
                            RecordedPrograms.COLUMN_RECORDING_DATA_BYTES,
                            COLUMN_STATE,
                        }
                        : new String[] {
                            RecordedPrograms.COLUMN_RECORDING_DURATION_MILLIS,
                            RecordedPrograms.COLUMN_RECORDING_DATA_BYTES,
                        };
        long totalBytes = calculateRecordingSizeInBytes(recordingDir);
        boolean durationOff;
        boolean bytesMissing;
        boolean stateNotFinished;
        try (Cursor c =
                context.getContentResolver()
                        .query(
                                RecordedPrograms.CONTENT_URI,
                                projection,
                                selection,
                                selectionArgs,
                                null)) {
            if (c == null || !c.moveToFirst()) {
                return;
            }
            durationOff = Math.abs(c.getLong(0) - durationMs) > MAX_DURATION_ERROR_MS;
            bytesMissing = totalBytes > 0 && c.getLong(1) <= 0;
            stateNotFinished =
                    hasState && !RecordedProgramState.FINISHED.name().equals(c.getString(2));
            if (!durationOff && !bytesMissing && !stateNotFinished) {
                return;
            }
        }
        ContentValues values = new ContentValues();
        if (durationOff) {
            values.put(RecordedPrograms.COLUMN_RECORDING_DURATION_MILLIS, durationMs);
            values.put(RecordedPrograms.COLUMN_END_TIME_UTC_MILLIS, startMs + durationMs);
        }
        if ((bytesMissing || durationOff) && totalBytes > 0) {
            values.put(RecordedPrograms.COLUMN_RECORDING_DATA_BYTES, totalBytes);
        }
        if (stateNotFinished) {
            values.put(COLUMN_STATE, RecordedProgramState.FINISHED.name());
        }
        context.getContentResolver()
                .update(RecordedPrograms.CONTENT_URI, values, selection, selectionArgs);
        if (durationOff) {
            Log.i(TAG, "Set the recorded program length of " + recordingDir.getName() + " to "
                    + durationMs + " ms");
        } else {
            Log.i(TAG, "Updated recorded program metadata for " + recordingDir.getName());
        }
    }

    private static long calculateRecordingSizeInBytes(File recordingDir) {
        File[] files = recordingDir.listFiles();
        if (files == null) {
            return 0;
        }
        long total = 0;
        for (File file : files) {
            if (file.isFile()) {
                total += file.length();
            }
        }
        return total;
    }

    private static boolean hasStateColumn(Context context) {
        Uri uri = RecordedPrograms.CONTENT_URI;
        Bundle result =
                context.getContentResolver()
                        .call(uri, TvContract.METHOD_GET_COLUMNS, uri.toString(), null);
        if (result == null) {
            return false;
        }
        String[] columns = result.getStringArray(TvContract.EXTRA_EXISTING_COLUMN_NAMES);
        return columns != null && Arrays.asList(columns).contains(COLUMN_STATE);
    }

    /**
     * Returns the duration stored for the first track, or -1 if there is none.
     */
    private static long getDurationUs(List<BufferManager.TrackFormat> tracks) {
        if (tracks.isEmpty()) {
            return -1;
        }
        MediaFormat format = tracks.get(0).mediaFormat;
        return format.containsKey(MediaFormat.KEY_DURATION)
                ? format.getLong(MediaFormat.KEY_DURATION)
                : -1;
    }

    private static void setDurationUs(List<BufferManager.TrackFormat> tracks, long durationUs) {
        for (BufferManager.TrackFormat track : tracks) {
            track.mediaFormat.setLong(MediaFormat.KEY_DURATION, durationUs);
        }
    }

    private static long getLastIndexedUs(
            DvrStorageManager storage, List<BufferManager.TrackFormat> tracks) {
        long lastUs = 0;
        for (BufferManager.TrackFormat track : tracks) {
            try {
                List<BufferManager.PositionHolder> positions =
                        storage.readIndexFile(track.trackId);
                if (!positions.isEmpty()) {
                    lastUs = Math.max(lastUs, positions.get(positions.size() - 1).positionUs);
                }
            } catch (IOException e) {
                // A cut-off index: go by the other tracks.
                Log.w(TAG, "Unreadable index for track " + track.trackId, e);
            }
        }
        return lastUs;
    }
}
