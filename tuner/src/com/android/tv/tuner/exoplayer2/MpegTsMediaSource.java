/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tv.tuner.exoplayer2;

import androidx.annotation.Nullable;

import androidx.media3.exoplayer.source.BaseMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.datasource.TransferListener;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Assertions;

/** {@link MediaSource} that extracts sample data using a {@link SampleExtractor}. */

@OptIn(markerClass = UnstableApi.class)
public final class MpegTsMediaSource extends BaseMediaSource {

    private static final String TAG = "MpegTsMediaSource";
    private static final MediaItem MEDIA_ITEM =
            new MediaItem.Builder().setMediaId(TAG).build();

    private final SampleExtractor mSampleExtractor;

    /**
     * Creates a new sample source that extracts samples using {@code mSampleExtractor}.
     *
     * @param sampleExtractor a sample extractor for accessing media samples
     */
    public MpegTsMediaSource(SampleExtractor sampleExtractor) {
        mSampleExtractor = Assertions.checkNotNull(sampleExtractor);
    }

    @Override
    public MediaItem getMediaItem() {
        return MEDIA_ITEM;
    }

    @Override
    protected void prepareSourceInternal(@Nullable TransferListener mediaTransferListener) {
        // Unknown duration and dynamic: the TS stream keeps growing. A fixed duration makes
        // Media3's stuck-player detection fail playback after 60 s past the "end".
        refreshSourceInfo(
                new SinglePeriodTimeline(
                        /* durationUs= */ C.TIME_UNSET,
                        /* isSeekable= */ false,
                        /* isDynamic= */ true,
                        /* useLiveConfiguration= */ false,
                        /* manifest= */ null,
                        MEDIA_ITEM));
    }

    @Override
    protected void releaseSourceInternal() {
        // Do nothing
    }

    @Override
    public void maybeThrowSourceInfoRefreshError() {
        // Do nothing
    }

    @Override
    public MpegTsMediaPeriod createPeriod(
            MediaPeriodId id,
            Allocator allocator,
            long startPositionUs) {
        return new MpegTsMediaPeriod(mSampleExtractor);
    }

    @Override
    public void releasePeriod(MediaPeriod mediaPeriod) {
        ((MpegTsMediaPeriod) mediaPeriod).release();
    }
}
