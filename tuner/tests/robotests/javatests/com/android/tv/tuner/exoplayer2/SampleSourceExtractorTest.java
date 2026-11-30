/*
 * Copyright (C) 2015 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertWithMessage;

import static junit.framework.Assert.fail;

import android.net.Uri;
import android.os.HandlerThread;
import android.os.Looper;

import com.android.tv.testing.constants.ConfigConstants;
import com.android.tv.tuner.exoplayer2.buffer.PlaybackBufferListener;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.decoder.DecoderInputBuffer;
import com.google.android.exoplayer2.upstream.DataSource;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Tests for {@link ExoPlayerSampleExtractor}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = ConfigConstants.SDK)
public class SampleSourceExtractorTest {
    // Maximum bandwidth of 1080p channel is about 2.2MB/s. 2MB for a sample will suffice.
    private static final int SAMPLE_BUFFER_SIZE = 1024 * 1024 * 2;
    private static final int CONSUMING_SAMPLES_PERIOD = 100;
    private Uri testStreamUri;
    private HandlerThread handlerThread;

    @Before
    public void setUp() {
        testStreamUri = Uri.parse("asset:///capture_stream.ts");
        handlerThread = new HandlerThread("test");
    }

    @Test
    public void testTrickplayDisabled() throws Throwable {
        DataSource source = new AssetDataSource(RuntimeEnvironment.application);
        MockPlaybackBufferListener listener = new MockPlaybackBufferListener();
        ExoPlayerSampleExtractor extractor =
                new ExoPlayerSampleExtractor(
                        testStreamUri,
                        source,
                        /* bufferManager= */ null,
                        listener,
                        /* isRecording= */ false,
                        handlerThread,
                        (bufferManager, bufferListener, enableTrickplay, bufferReason) -> null);
        assertWithMessage("Trickplay should be disabled").that(listener.getLastState()).isFalse();
        // Prepares the extractor.
        AtomicBoolean prepared = new AtomicBoolean();
        SampleExtractor.Callback callback = () -> prepared.set(true);
        extractor.prepare(callback);
        // Looper is not available until prepare is called at least once
        Looper handlerLooper = handlerThread.getLooper();
        try {
            while (!prepared.get()) {
                ShadowLooper.getShadowMainLooper().runOneTask();
                Shadows.shadowOf(handlerLooper).runOneTask();
                // Re-throws any exception that happened while preparing.
                extractor.prepare(callback);
            }
        } catch (IOException e) {
            fail("Exception occurred while preparing: " + e.getMessage());
        }
        // Selects all tracks.
        int trackCount = extractor.getTrackGroups().length;
        for (int i = 0; i < trackCount; ++i) {
            extractor.selectTrack(i);
        }
        // Consumes over some period.
        DecoderInputBuffer sampleHolder =
                new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
        sampleHolder.ensureSpaceForWrite(SAMPLE_BUFFER_SIZE);

        Shadows.shadowOf(handlerLooper).idle();
        for (int i = 0; i < CONSUMING_SAMPLES_PERIOD; ++i) {
            boolean found = false;
            while (!found) {
                for (int j = 0; j < trackCount; ++j) {
                    sampleHolder.clear();
                    int result = extractor.readSample(j, sampleHolder);
                    if (result == C.RESULT_BUFFER_READ) {
                        if (sampleHolder.isEndOfStream()) {
                            fail("Failed to read samples");
                        }
                        found = true;
                        break;
                    }
                }
                Shadows.shadowOf(handlerLooper).runOneTask();
                ShadowLooper.getShadowMainLooper().runOneTask();
            }
        }
        extractor.release();
    }

    /** Records the trickplay availability reported by the extractor. */
    public static class MockPlaybackBufferListener implements PlaybackBufferListener {
        private Boolean mLastState;
        private boolean mIsReportedDiskTooSlow;

        public Boolean getLastState() {
            return mLastState;
        }

        public boolean isReportedDiskTooSlow() {
            return mIsReportedDiskTooSlow;
        }

        // PlaybackBufferListener
        @Override
        public void onBufferStartTimeChanged(long startTimeMs) {
            // No-op.
        }

        @Override
        public void onBufferStateChanged(boolean available) {
            mLastState = available;
        }

        @Override
        public void onDiskTooSlow() {
            mIsReportedDiskTooSlow = true;
        }
    }
}
