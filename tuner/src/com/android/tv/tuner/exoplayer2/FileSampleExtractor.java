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

package com.android.tv.tuner.exoplayer2;

import dagger.assisted.Assisted;
import dagger.assisted.AssistedFactory;
import dagger.assisted.AssistedInject;

import android.media.MediaFormat;
import android.os.Handler;
import androidx.annotation.Nullable;

import com.android.tv.tuner.exoplayer2.buffer.BufferManager;
import com.android.tv.tuner.exoplayer2.buffer.PlaybackBufferListener;
import com.android.tv.tuner.exoplayer2.buffer.RecordingSampleBuffer;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.common.TrackGroup;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.common.MimeTypes;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * A class that plays a recorded stream without using {@link android.media.MediaExtractor}, since
 * all samples are extracted and stored to the permanent storage already.
 */
public class FileSampleExtractor implements SampleExtractor {
    private static final String TAG = "FileSampleExtractor";
    private static final boolean DEBUG = false;
    private final long mRecordingDurationMs;
    private IOException mOnPrepareException = null;

    private boolean mReleased;
    private final BufferManager mBufferManager;
    private final PlaybackBufferListener mBufferListener;
    private BufferManager.SampleBuffer mSampleBuffer;
    private final RecordingSampleBuffer.Factory mRecordingSampleBufferFactory;
    private TrackGroupArray mTrackGroupArray = new TrackGroupArray();
    private final Runnable mRunnable;
    private Callback mCallback;

    /**
     * Factory for {@link FileSampleExtractor}}.
     */
    @AssistedFactory
    public interface Factory {
        FileSampleExtractor create(
                BufferManager bufferManager,
                PlaybackBufferListener bufferListener,
                long durationMs);
    }

    @AssistedInject
    public FileSampleExtractor(
            @Assisted BufferManager bufferManager,
            @Assisted PlaybackBufferListener bufferListener,
            @Assisted long durationMs,
            RecordingSampleBuffer.Factory recordingSampleBufferFactory) {
        mBufferManager = bufferManager;
        mBufferListener = bufferListener;
        mRecordingSampleBufferFactory = recordingSampleBufferFactory;
        mRecordingDurationMs = durationMs;
        mRunnable = () -> {
            try {
                handlePrepare();
            } catch (IOException e) {
                mOnPrepareException = e;
            }
        };
    }

    @Override
    public void maybeThrowError() throws IOException {
        if (mOnPrepareException != null) {
            throw mOnPrepareException;
        }
    }

    @Override
    public void prepare(Callback callback) {
        mCallback = callback;
        mRunnable.run();
    }

    private void handlePrepare() throws IOException {
        List<BufferManager.TrackFormat> trackFormatList = mBufferManager.readTrackInfoFiles();
        if (trackFormatList == null || trackFormatList.isEmpty()) {
            throw new IOException("Cannot find meta files for the recording.");
        }
        List<Format> formats = ImmutableList.copyOf(
                Lists.transform(trackFormatList, tf -> createFormat(tf.mediaFormat)));
        Format videoFormat = Iterables.find(formats, f -> MimeTypes.isVideo(f.sampleMimeType));
        Iterable<TrackGroup> captionTrackGroups = new ArrayList<>();
        if (videoFormat != null) {
            Format textFormat =
                    new Format.Builder()
                            .setSampleMimeType(MimeTypes.APPLICATION_CEA708)
                            .setLanguage(videoFormat.language)
                            .build();
            captionTrackGroups = ImmutableList.of(new TrackGroup(textFormat));
        }
        Iterable<TrackGroup> trackGroups =
                Iterables.concat(Iterables.transform(formats, TrackGroup::new), captionTrackGroups);
        mTrackGroupArray = new TrackGroupArray(Iterables.toArray(trackGroups, TrackGroup.class));
        mSampleBuffer =
                mRecordingSampleBufferFactory.create(
                        mBufferManager,
                        mBufferListener,
                        true,
                        RecordingSampleBuffer.BUFFER_REASON_RECORDED_PLAYBACK);
        mSampleBuffer.init(Lists.transform(trackFormatList, tf -> tf.trackId), formats);
        mCallback.onPrepared();
    }

    private Format createFormat(MediaFormat mediaFormat) {
        String mimeType = mediaFormat.getString(android.media.MediaFormat.KEY_MIME);
        String language = getOptionalStringV16(mediaFormat, android.media.MediaFormat.KEY_LANGUAGE);
        int maxInputSize =
                getOptionalIntegerV16(mediaFormat, android.media.MediaFormat.KEY_MAX_INPUT_SIZE);
        int width = getOptionalIntegerV16(mediaFormat, android.media.MediaFormat.KEY_WIDTH);
        int height = getOptionalIntegerV16(mediaFormat, android.media.MediaFormat.KEY_HEIGHT);
        int rotationDegrees = getOptionalIntegerV16(mediaFormat, "rotation-degrees");
        int channelCount =
                getOptionalIntegerV16(mediaFormat, android.media.MediaFormat.KEY_CHANNEL_COUNT);
        int sampleRate =
                getOptionalIntegerV16(mediaFormat, android.media.MediaFormat.KEY_SAMPLE_RATE);
        ArrayList<byte[]> initializationData = new ArrayList<>();
        for (int i = 0; mediaFormat.containsKey("csd-" + i); i++) {
            ByteBuffer buffer = mediaFormat.getByteBuffer("csd-" + i);
            byte[] data = new byte[buffer.limit()];
            buffer.get(data);
            initializationData.add(data);
            buffer.flip();
        }
        int pcmEncoding =
                MimeTypes.AUDIO_RAW.equals(mimeType) ? C.ENCODING_PCM_16BIT : Format.NO_VALUE;
        Format.Builder builder =
                new Format.Builder()
                        .setSampleMimeType(mimeType)
                        .setLanguage(language)
                        .setMaxInputSize(maxInputSize)
                        .setInitializationData(initializationData);
        if (MimeTypes.isAudio(mimeType)) {
            builder.setChannelCount(channelCount)
                    .setSampleRate(sampleRate)
                    .setPcmEncoding(pcmEncoding);
        } else if (MimeTypes.isVideo(mimeType)) {
            builder.setWidth(width).setHeight(height);
            if (rotationDegrees != Format.NO_VALUE) {
                builder.setRotationDegrees(rotationDegrees);
            }
        }
        return builder.build();
    }

    @Nullable
    private static String getOptionalStringV16(MediaFormat mediaFormat, String key) {
        return mediaFormat.containsKey(key) ? mediaFormat.getString(key) : null;
    }

    private static int getOptionalIntegerV16(MediaFormat mediaFormat, String key) {
        return mediaFormat.containsKey(key) ? mediaFormat.getInteger(key) : Format.NO_VALUE;
    }

    @Override
    public TrackGroupArray getTrackGroups() {
        return mTrackGroupArray;
    }

    @Override
    public void getTrackMediaFormat(int track, FormatHolder outMediaFormatHolder) {
        outMediaFormatHolder.format = mTrackGroupArray.get(track).getFormat(0);
    }

    @Override
    public void release() {
        if (!mReleased) {
            if (mSampleBuffer != null) {
                try {
                    mSampleBuffer.release();
                } catch (IOException e) {
                    // Do nothing. Playback ends now.
                }
            }
        }
        mReleased = true;
    }

    @Override
    public void selectTrack(int index) {
        mSampleBuffer.selectTrack(index);
    }

    @Override
    public void deselectTrack(int index) {
        mSampleBuffer.deselectTrack(index);
    }

    @Override
    public long getBufferedPositionUs() {
        return C.msToUs(mRecordingDurationMs);
    }

    @Override
    public long getNextLoadPositionUs() {
        return C.TIME_END_OF_SOURCE;
    }

    @Override
    public void seekTo(long positionUs) {
        mSampleBuffer.seekTo(positionUs);
    }

    @Override
    public int readSample(int track, DecoderInputBuffer sampleHolder) {
        return mSampleBuffer.readSample(track, sampleHolder);
    }

    @Override
    public boolean continueLoading(long positionUs) {
        return mSampleBuffer.continueLoading(positionUs);
    }

    @Override
    public void setOnCompletionListener(OnCompletionListener listener, Handler handler) {}
}
