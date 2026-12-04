/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.tv.tuner.tvinput;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.tv.common.BaseApplication;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Serves the pictures {@link RecordingThumbnails} makes of recordings, which are in this app's
 * own storage, to Live TV: {@code content://<authority>/<recording directory name>}.
 */
public class RecordingThumbnailProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new SecurityException("Read only: " + uri);
        }
        List<String> segments = uri.getPathSegments();
        if (segments.size() != 1
                || !RecordingThumbnails.RECORDING_DIR_NAME.matcher(segments.get(0)).matches()) {
            throw new FileNotFoundException(uri.toString());
        }
        List<File> rootDirs =
                BaseApplication.getSingletons(getContext())
                        .getRecordingStorageStatusManager()
                        .getAllRecordingRootDataDirectories();
        for (File rootDir : rootDirs) {
            File thumbnail =
                    new File(
                            new File(rootDir, segments.get(0)),
                            RecordingThumbnails.THUMBNAIL_FILE_NAME);
            if (thumbnail.isFile()) {
                return ParcelFileDescriptor.open(thumbnail, ParcelFileDescriptor.MODE_READ_ONLY);
            }
        }
        throw new FileNotFoundException(uri.toString());
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return "image/jpeg";
    }

    @Nullable
    @Override
    public Cursor query(
            @NonNull Uri uri,
            @Nullable String[] projection,
            @Nullable String selection,
            @Nullable String[] selectionArgs,
            @Nullable String sortOrder) {
        return null;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(
            @NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(
            @NonNull Uri uri,
            @Nullable ContentValues values,
            @Nullable String selection,
            @Nullable String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
