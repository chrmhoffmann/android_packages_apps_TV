/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.tv.tuner.player;

import androidx.media3.common.C;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.annotation.OptIn;
import androidx.media3.common.util.Assertions;
import androidx.media3.common.util.UnstableApi;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** A {@link MediaPeriod} that extracts data using an {@link SampleExtractor}. */
@OptIn(markerClass = UnstableApi.class)
/* package */ final class MpegTsMediaPeriod implements MediaPeriod, SampleExtractor.Callback {

    private static final int TRACK_STATE_DISABLED = 0;
    private static final int TRACK_STATE_ENABLED = 1;
    private static final int TRACK_STATE_FORMAT_SENT = 2;

    private final SampleExtractor mExtractor;
    private final ArrayList<SampleStreamImpl> mSampleStreams = new ArrayList<>();
    private final List<Integer> mTrackStates = new ArrayList<>();
    private final List<Boolean> mPendingDiscontinuities = new ArrayList<>();

    private boolean mPrepared;
    private long mLastSeekPositionUs;
    private long mPendingSeekPositionUs;
    private Callback mCallback;
    private IOException mExceptionOnPrepare;

    public MpegTsMediaPeriod(SampleExtractor extractor) {
        this.mExtractor = extractor;
    }

    @Override
    public void prepare(Callback callback, long positionUs) {
        mCallback = callback;
        try {
            mExtractor.prepare(this);
        } catch (IOException e) {
            mExceptionOnPrepare = e;
        }
    }

    private void enable(int track) {
        Assertions.checkState(mPrepared);
        Assertions.checkState(mTrackStates.get(track) == TRACK_STATE_DISABLED);
        mTrackStates.set(track, TRACK_STATE_ENABLED);
        mExtractor.selectTrack(track);
    }

    private void disable(int track) {
        Assertions.checkState(mPrepared);
        Assertions.checkState(mTrackStates.get(track) != TRACK_STATE_DISABLED);
        mExtractor.deselectTrack(track);
        mPendingDiscontinuities.set(track, false);
        mTrackStates.set(track, TRACK_STATE_DISABLED);
    }

    @Override
    public void maybeThrowPrepareError() throws IOException {
        if (mExceptionOnPrepare != null) {
            IOException e = mExceptionOnPrepare;
            mExceptionOnPrepare = null;
            throw e;
        }
    }

    @Override
    public TrackGroupArray getTrackGroups() {
        return mExtractor.getTrackGroups();
    }

    @Override
    public long selectTracks(
            ExoTrackSelection[] selections,
            boolean[] mayRetainStreamFlags,
            SampleStream[] streams,
            boolean[] streamResetFlags,
            long positionUs) {
        TrackGroupArray trackGroups = mExtractor.getTrackGroups();
        boolean initialSelection = mSampleStreams.isEmpty();
        for (int i = 0; i < selections.length; i++) {
            if (streams[i] != null && (selections[i] == null || !mayRetainStreamFlags[i])) {
                SampleStreamImpl stream = (SampleStreamImpl) streams[i];
                disable(stream.mIndex);
                mSampleStreams.remove(stream);
                streams[i] = null;
            }
            if (streams[i] == null && selections[i] != null) {
                int index = trackGroups.indexOf(selections[i].getTrackGroup());
                SampleStreamImpl stream = new SampleStreamImpl(index);
                mSampleStreams.add(stream);
                streams[i] = stream;
                streamResetFlags[i] = true;
                enable(index);
            }
        }
        // Only position the extractor when the period starts. A later change, e.g. picking
        // subtitles, must not seek the tracks that keep playing: that drops the buffered audio and
        // video and stalls playback. The sample buffers start a newly selected track at the
        // current position.
        if (initialSelection) {
            seekToUsInternal(positionUs, positionUs != 0);
        }
        return positionUs;
    }

    @Override
    public void discardBuffer(long positionUs, boolean toKeyframe) {
        // Handled by extractor
    }

    @Override
    public void reevaluateBuffer(long positionUs) {
        // Do nothing.
    }

    @Override
    public boolean continueLoading(LoadingInfo loadingInfo) {
        return mExtractor.continueLoading(loadingInfo.playbackPositionUs);
    }

    @Override
    public boolean isLoading() {
        // The extractor keeps reading the live/recorded stream once prepared.
        return mPrepared;
    }

    @Override
    public long readDiscontinuity() {
        boolean notifyDiscontinuity = false;
        for (int i = 0; i < mPendingDiscontinuities.size(); i++) {
            if (mPendingDiscontinuities.get(i)) {
                mPendingDiscontinuities.set(i, false);
                notifyDiscontinuity = true;
            }
        }
        return (notifyDiscontinuity ? mLastSeekPositionUs : C.TIME_UNSET);
    }

    @Override
    public long getNextLoadPositionUs() {
        return mExtractor.getNextLoadPositionUs();
    }

    @Override
    public long getBufferedPositionUs() {
        return mExtractor.getBufferedPositionUs();
    }

    @Override
    public long seekToUs(long positionUs) {
        for (int i = 0; i < mSampleStreams.size(); i++) {
            mSampleStreams.get(i).reset();
        }
        seekToUsInternal(positionUs, false);
        return positionUs;
    }

    private void seekToUsInternal(long positionUs, boolean force) {
        // Unless forced, avoid duplicate calls to the underlying extractor's seek method
        // in the case that there have been no interleaving calls to readSample.
        if (force || mPendingSeekPositionUs != positionUs) {
            mLastSeekPositionUs = positionUs;
            mPendingSeekPositionUs = positionUs;
            mExtractor.seekTo(positionUs);
            for (int i = 0; i < mTrackStates.size(); ++i) {
                if (mTrackStates.get(i) != TRACK_STATE_DISABLED) {
                    mPendingDiscontinuities.set(i, true);
                }
            }
        }
    }

    @Override
    public long getAdjustedSeekPositionUs(long positionUs, SeekParameters seekParameters) {
        return positionUs;
    }

    @Override
    public void onPrepared() {
        mPrepared = true;
        int trackCount = mExtractor.getTrackGroups().length;
        mTrackStates.clear();
        mPendingDiscontinuities.clear();
        for (int i = 0; i < trackCount; ++i) {
            mTrackStates.add(i, TRACK_STATE_DISABLED);
            mPendingDiscontinuities.add(i, false);
        }
        mCallback.onPrepared(this);
    }

    public void release() {
        mExtractor.release();
    }

    private final class SampleStreamImpl implements SampleStream {

        private static final int STREAM_STATE_SEND_FORMAT = 0;
        private static final int STREAM_STATE_SEND_SAMPLE = 1;
        private static final int STREAM_STATE_END_OF_STREAM = 2;
        private final int mIndex;

        private int streamState;

        /**
         * One-sample lookahead. The extractor consumes a sample on every read, but Media3
         * renderers may peek at the next sample ({@link SampleStream#FLAG_PEEK}) or read it
         * without its data ({@link SampleStream#FLAG_OMIT_SAMPLE_DATA}).
         */
        private final DecoderInputBuffer mPeekedSample =
                new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);

        private boolean mHasPeekedSample;

        SampleStreamImpl(int index) {
            mIndex = index;
        }

        void reset() {
            if (streamState == STREAM_STATE_END_OF_STREAM) {
                streamState = STREAM_STATE_SEND_SAMPLE;
            }
            mHasPeekedSample = false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void maybeThrowError() throws IOException {
            mExtractor.maybeThrowError();
        }

        @Override
        public int readData(
                FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
            Assertions.checkState(mPrepared);
            Assertions.checkState(mTrackStates.get(mIndex) != TRACK_STATE_DISABLED);
            if (mPendingDiscontinuities.get(mIndex)) {
                return C.RESULT_NOTHING_READ;
            }
            boolean requireFormat = (readFlags & FLAG_REQUIRE_FORMAT) != 0;
            if (requireFormat || mTrackStates.get(mIndex) != TRACK_STATE_FORMAT_SENT) {
                mExtractor.getTrackMediaFormat(mIndex, formatHolder);
                if ((readFlags & FLAG_PEEK) == 0) {
                    mTrackStates.set(mIndex, TRACK_STATE_FORMAT_SENT);
                }
                return C.RESULT_FORMAT_READ;
            }
            mPendingSeekPositionUs = C.TIME_UNSET;
            if (readFlags == 0 && !mHasPeekedSample) {
                // Common case: read straight into the renderer's buffer.
                return toSampleStreamResult(mExtractor.readSample(mIndex, buffer), buffer);
            }
            if (!mHasPeekedSample) {
                mPeekedSample.clear();
                int result =
                        toSampleStreamResult(
                                mExtractor.readSample(mIndex, mPeekedSample), mPeekedSample);
                if (result != C.RESULT_BUFFER_READ) {
                    return result;
                }
                mPeekedSample.flip();
                mHasPeekedSample = true;
            }
            buffer.timeUs = mPeekedSample.timeUs;
            buffer.setFlags(
                    (mPeekedSample.isKeyFrame() ? C.BUFFER_FLAG_KEY_FRAME : 0)
                            | (mPeekedSample.isEndOfStream() ? C.BUFFER_FLAG_END_OF_STREAM : 0));
            if ((readFlags & FLAG_OMIT_SAMPLE_DATA) == 0 && mPeekedSample.data != null) {
                ByteBuffer data = mPeekedSample.data;
                buffer.ensureSpaceForWrite(data.remaining());
                buffer.data.put(data.duplicate());
            }
            if ((readFlags & FLAG_PEEK) == 0) {
                mHasPeekedSample = false;
            }
            return C.RESULT_BUFFER_READ;
        }

        /**
         * The extractor reports the end of a track as {@link C#RESULT_END_OF_INPUT}, which is not
         * a {@link SampleStream} result: renderers only finish on a buffer flagged {@link
         * C#BUFFER_FLAG_END_OF_STREAM}. Without this, recorded playback freezes on its last frame
         * and never reaches {@code STATE_ENDED}.
         */
        private int toSampleStreamResult(int extractorResult, DecoderInputBuffer buffer) {
            if (extractorResult != C.RESULT_END_OF_INPUT) {
                return extractorResult;
            }
            buffer.clear();
            buffer.timeUs = C.TIME_END_OF_SOURCE;
            buffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
            return C.RESULT_BUFFER_READ;
        }

        @Override
        public int skipData(long positionUs) {
            if (positionUs > 0 && streamState != STREAM_STATE_END_OF_STREAM) {
                streamState = STREAM_STATE_END_OF_STREAM;
                return 1;
            }
            return 0;
        }
    }
}
