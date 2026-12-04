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

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioCapabilities;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.text.TextRenderer;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo;
import androidx.media3.exoplayer.trackselection.TrackSelection;

import com.android.tv.tuner.data.Cea708Data;
import com.android.tv.tuner.data.Cea708Data.CaptionEvent;
import com.android.tv.tuner.data.Cea708Parser;
import com.android.tv.tuner.source.TsDataSource;
import com.android.tv.tuner.tvinput.debug.TunerDebug;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** MPEG-2 TS stream player implementation using Media3 ExoPlayer. */
@OptIn(markerClass = UnstableApi.class)
public class MpegTsPlayer implements Player.Listener, AnalyticsListener {

    /** Interface definition for a callback to be notified of changes in player state. */
    public interface Callback {
        /**
         * Called when player state changes.
         *
         * @param playbackState notifies the updated player state.
         */
        void onStateChanged(@PlayerState int playbackState);

        /** Called when player has ended with an error. */
        void onError(Exception e);

        /** Called when size of input video to the player changes. */
        void onVideoSizeChanged(int width, int height, float pixelWidthHeightRatio);

        /** Called when player rendered its first frame. */
        void onRenderedFirstFrame();

        /** Called when audio stream is unplayable. */
        void onAudioUnplayable();

        /** Called when player drops some frames. */
        void onSmoothTrickplayForceStopped();
    }

    /** Interface definition for a callback to be notified of changes on video display. */
    public interface VideoEventListener {
        /** Notifies the caption event. */
        void onEmitCaptionEvent(CaptionEvent event);

        /** Notifies the discovered caption service number. */
        void onDiscoverCaptionServiceNumber(int serviceNumber);

        /**
         * Notifies the DVB subtitle cues to show now, bitmaps placed on the video, or an empty
         * list to show none.
         */
        void onDvbSubtitleCues(List<Cue> cues);
    }

    public static final int MIN_BUFFER_MS = 0;
    public static final int MIN_REBUFFER_MS = 500;

    @IntDef({TRACK_TYPE_VIDEO, TRACK_TYPE_AUDIO, TRACK_TYPE_TEXT})
    @Retention(RetentionPolicy.SOURCE)
    public @interface TrackType {}

    public static final int TRACK_TYPE_VIDEO = 0;
    public static final int TRACK_TYPE_AUDIO = 1;
    public static final int TRACK_TYPE_TEXT = 2;

    @Retention(RetentionPolicy.SOURCE)
    @IntDef({STATE_IDLE, STATE_BUFFERING, STATE_READY, STATE_ENDED})
    public @interface PlayerState {}

    public static final int STATE_IDLE = Player.STATE_IDLE;
    public static final int STATE_BUFFERING = Player.STATE_BUFFERING;
    public static final int STATE_READY = Player.STATE_READY;
    public static final int STATE_ENDED = Player.STATE_ENDED;

    /** Start playback after 500 ms of buffered media (Media3 default 1 s) for faster zapping. */
    private static final int BUFFER_FOR_PLAYBACK_MS = 500;

    private final ExoPlayer mPlayer;
    private final DefaultTrackSelector mTrackSelector;

    private DefaultTrackSelector.Parameters mTrackSelectorParameters;
    @Nullable private MappedTrackInfo mLastSeenMappedTrackInfo;
    private Callback mCallback;
    private TsDataSource mDataSource;
    private VideoEventListener mVideoEventListener;
    private boolean mDvbSubtitleSelected;
    private boolean mCaptionsAvailable = false;

    // Position snapshot taken on the player thread, so getCurrentPosition() can answer other
    // threads (e.g. TvInputService time-shift tracking on the main thread) without touching
    // mPlayer, which Media3 only allows on its application looper.
    private volatile long mPositionSnapshotMs;
    private volatile long mPositionSnapshotRealtimeMs;
    private volatile boolean mPositionAdvancing;

    /**
     * Creates MPEG2-TS stream player using the audio capabilities currently reported by the
     * platform.
     *
     * @param context       the application context
     * @param callback      callback for playback state changes
     */
    public MpegTsPlayer(Context context, Callback callback) {
        this(context, AudioCapabilities.getCapabilities(context), callback);
    }

    /**
     * Creates MPEG2-TS stream player.
     *
     * <p>When the connected HDMI sink advertises {@code ENCODING_AC3} / {@code ENCODING_E_AC3} in
     * {@code audioCapabilities}, AC-3 and E-AC-3 tracks are passed through to the sink instead of
     * being decoded by a framework MediaCodec. This keeps surround passthrough working and avoids
     * vendor AC-3/E-AC-3 decoders that are passthrough-only stubs without a Dolby license.
     *
     * @param context           the application context
     * @param audioCapabilities the audio capabilities of the output sink, or {@code null} if unknown
     * @param callback          callback for playback state changes
     */
    public MpegTsPlayer(
            Context context, @Nullable AudioCapabilities audioCapabilities, Callback callback) {
        mTrackSelector = new DefaultTrackSelector(context);
        mTrackSelector.setParameters(
                mTrackSelector.buildUponParameters().setSelectUndeterminedTextLanguage(true));
        mTrackSelectorParameters = mTrackSelector.getParameters();
        // The player is created and used on the session worker thread, which becomes its
        // application looper.
        mPlayer =
                new ExoPlayer.Builder(context, new TunerRenderersFactory(context, audioCapabilities))
                        .setTrackSelector(mTrackSelector)
                        .setLoadControl(
                                new DefaultLoadControl.Builder()
                                        .setBufferDurationsMs(
                                                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                                                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                                                BUFFER_FOR_PLAYBACK_MS,
                                                DefaultLoadControl
                                                        .DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                                        .build())
                        .build();
        mPlayer.addListener(this);
        mPlayer.addAnalyticsListener(this);
        mCallback = callback;
    }

    /**
     * Sets the video event listener.
     *
     * @param videoEventListener the listener for video events
     */
    public void setVideoEventListener(VideoEventListener videoEventListener) {
        mVideoEventListener = videoEventListener;
    }

    /**
     * Sets the closed caption service number.
     *
     * @param captionServiceNumber the service number of CEA-708 closed caption
     */
    public void setCaptionServiceNumber(int captionServiceNumber) {
        if (captionServiceNumber == Cea708Data.EMPTY_SERVICE_NUMBER) return;
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (mappedTrackInfo != null) {
            int rendererCount = mappedTrackInfo.getRendererCount();
            for (int rendererIndex = 0; rendererIndex < rendererCount; rendererIndex++) {
                if (mappedTrackInfo.getRendererType(rendererIndex) == C.TRACK_TYPE_TEXT) {
                    TrackGroupArray trackGroupArray = mappedTrackInfo.getTrackGroups(rendererIndex);
                    for (int i = 0; i < trackGroupArray.length; i++) {
                        Format format = trackGroupArray.get(i).getFormat(0);
                        if (isDvbSubtitle(format)) {
                            continue;
                        }
                        int readServiceNumber = format.accessibilityChannel;
                        int serviceNumber =
                                readServiceNumber == Format.NO_VALUE ? 1 : readServiceNumber;
                        if (serviceNumber == captionServiceNumber) {
                            mDvbSubtitleSelected = false;
                            setSelectedTrack(TRACK_TYPE_TEXT, i);
                        }
                    }
                }
            }
        }
    }

    /**
     * Invoked each time there is a change in the {@link Cue}s to be rendered
     *
     * @param cues The {@link Cue}s to be rendered, or an empty list if no cues are to be rendered.
     */
    @Override
    public void onCues(CueGroup cueGroup) {
        List<Cue> cues = cueGroup.cues;
        if (mDvbSubtitleSelected) {
            mVideoEventListener.onDvbSubtitleCues(cues);
            return;
        }
        if (!mCaptionsAvailable && !cues.isEmpty()) {
            mCaptionsAvailable = true;
            notifyCaptionServiceNumbers();
        }
        mVideoEventListener.onEmitCaptionEvent(
                new CaptionEvent(
                        Cea708Parser.CAPTION_EMIT_TYPE_COMMAND_DFX,
                        new Cea708Data.CaptionWindow(
                                /* id= */ 0,
                                /* visible= */ true,
                                /* rowlock= */ false,
                                /* columnLock= */ false,
                                /* priority= */ 3,
                                /* relativePositioning= */ true,
                                /* anchorVertical= */ 0,
                                /* anchorHorizontal= */ 0,
                                /* anchorId= */ 0,
                                /* rowCount= */ 0,
                                /* columnCount= */ 0,
                                /* penStyle= */ 0,
                                /* windowStyle= */ 2)));
        mVideoEventListener.onEmitCaptionEvent(
                new CaptionEvent(Cea708Parser.CAPTION_EMIT_TYPE_BUFFER, cues));
    }

    /**
     * Sets the surface for the player.
     *
     * @param surface the {@link Surface} to render video
     */
    public void setSurface(Surface surface) {
        mPlayer.setVideoSurface(surface);
    }

    /**
     * Prepares player.
     */
    public void prepare(TsDataSource dataSource, MediaSource mediaSource) {
        mDataSource = dataSource;
        mPlayer.setMediaSource(mediaSource);
        mPlayer.prepare();
    }

    /** Returns {@link TsDataSource} which provides MPEG2-TS stream. */
    public TsDataSource getDataSource() {
        return mDataSource;
    }

    /**
     * Sets the player state to pause or play.
     *
     * @param playWhenReady sets the player state to being ready to play when {@code true}, sets the
     *                      player state to being paused when {@code false}
     */
    public void setPlayWhenReady(boolean playWhenReady) {
        mPlayer.setPlayWhenReady(playWhenReady);
    }

    /**
     * Seeks to the specified position of the current playback.
     *
     * @param positionMs the specified position in milli seconds.
     */
    public void seekTo(long positionMs) {
        mPlayer.seekTo(positionMs);
    }

    /** Releases the player. */
    public void release() {
        if (mDataSource != null) {
            mDataSource = null;
        }
        mCaptionsAvailable = false;
        mCallback = null;
        mPlayer.release();
    }

    /** Returns the current status of the player. */
    public int getPlaybackState() {
        return mPlayer.getPlaybackState();
    }

    /** Returns {@code true} when the player is prepared to play, {@code false} otherwise. */
    public boolean isPrepared() {
        int state = getPlaybackState();
        return state == ExoPlayer.STATE_READY || state == ExoPlayer.STATE_BUFFERING;
    }

    /** Returns {@code true} when the player is being ready to play, {@code false} otherwise. */
    public boolean isPlaying() {
        int state = getPlaybackState();
        return (state == ExoPlayer.STATE_READY || state == ExoPlayer.STATE_BUFFERING)
                       && mPlayer.getPlayWhenReady();
    }

    /** Returns {@code true} when the player is buffering, {@code false} otherwise. */
    public boolean isBuffering() {
        return getPlaybackState() == ExoPlayer.STATE_BUFFERING;
    }

    /** Returns the current position of the playback in milli seconds. */
    public long getCurrentPosition() {
        if (Looper.myLooper() == mPlayer.getApplicationLooper()) {
            updatePositionSnapshot();
            return mPositionSnapshotMs;
        }
        long positionMs = mPositionSnapshotMs;
        if (mPositionAdvancing) {
            positionMs += SystemClock.elapsedRealtime() - mPositionSnapshotRealtimeMs;
        }
        return positionMs;
    }

    private void updatePositionSnapshot() {
        mPositionAdvancing = false;
        mPositionSnapshotMs = mPlayer.getCurrentPosition();
        mPositionSnapshotRealtimeMs = SystemClock.elapsedRealtime();
        mPositionAdvancing = mPlayer.isPlaying();
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        updatePositionSnapshot();
    }

    @Override
    public void onPositionDiscontinuity(
            Player.PositionInfo oldPosition,
            Player.PositionInfo newPosition,
            @Player.DiscontinuityReason int reason) {
        updatePositionSnapshot();
    }

    /**
     * Sets the volume of the audio.
     *
     * @param volume see also
     *               {@link Player#setVolume(float)}
     */
    public void setVolume(float volume) {
        mPlayer.setVolume(volume);
    }

    /**
     * Enables or disables audio and closed caption.
     *
     * @param enable enables the audio and closed caption when {@code true}, disables otherwise.
     */
    public void setAudioTrackAndClosedCaption(boolean enable) {
        //TODO Add handling to enable/disable audio and captions
    }

    @Override
    public void onTracksChanged(Tracks tracks) {
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (mappedTrackInfo != null && mappedTrackInfo != mLastSeenMappedTrackInfo) {
            if (mCallback != null
                    && mappedTrackInfo.getTypeSupport(C.TRACK_TYPE_AUDIO)
                            == MappedTrackInfo.RENDERER_SUPPORT_UNSUPPORTED_TRACKS) {
                mCallback.onAudioUnplayable();
            }
            mLastSeenMappedTrackInfo = mappedTrackInfo;
        }
        notifyCaptionServiceNumbers();
    }

    private void notifyCaptionServiceNumbers() {
        if (mVideoEventListener != null && mCaptionsAvailable) {
            MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
            if (mappedTrackInfo != null) {
                int rendererCount = mappedTrackInfo.getRendererCount();
                for (int rendererIndex = 0; rendererIndex < rendererCount; rendererIndex++) {
                    if (mappedTrackInfo.getRendererType(rendererIndex) == C.TRACK_TYPE_TEXT) {
                        TrackGroupArray trackGroupArray =
                                mappedTrackInfo.getTrackGroups(rendererIndex);
                        for (int i = 0; i < trackGroupArray.length; i++) {
                            Format format = trackGroupArray.get(i).getFormat(0);
                            if (isDvbSubtitle(format)) {
                                continue;
                            }
                            int serviceNumber = format.accessibilityChannel;
                            mVideoEventListener.onDiscoverCaptionServiceNumber(
                                    serviceNumber == Format.NO_VALUE ? 1 : serviceNumber);
                        }
                    }
                }
            }
        }
    }

    /**
     * Checks the stream for the renderer of required track type.
     *
     * @param trackType Returns {@code true} if the player has any renderer for track type
     * {@trackType}, {@code false} otherwise.
     */
    private boolean hasRendererType(int trackType) {
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (mappedTrackInfo != null) {
            int rendererCount = mappedTrackInfo.getRendererCount();
            for (int rendererIndex = 0; rendererIndex < rendererCount; rendererIndex++) {
                if (mappedTrackInfo.getRendererType(rendererIndex) == trackType) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Returns {@code true} if the player has any video track, {@code false} otherwise. */
    public boolean hasVideo() {
        return hasRendererType(C.TRACK_TYPE_VIDEO);
    }

    /** Returns {@code true} if the player has any audio track, {@code false} otherwise. */
    public boolean hasAudio() {
        return hasRendererType(C.TRACK_TYPE_AUDIO);
    }

    /** Returns whether the given text track carries DVB subtitles. */
    public static boolean isDvbSubtitle(@Nullable Format format) {
        return format != null && MimeTypes.APPLICATION_DVBSUBS.equals(format.sampleMimeType);
    }

    /**
     * Shows the DVB subtitles of the given text track through {@link
     * VideoEventListener#onDvbSubtitleCues}, or none for a negative index.
     */
    public void setDvbSubtitleTrack(int trackIndex) {
        if (trackIndex >= 0 && isDvbSubtitle(getTrackFormat(TRACK_TYPE_TEXT, trackIndex))) {
            if (mDvbSubtitleSelected && getSelectedTrack(TRACK_TYPE_TEXT) == trackIndex) {
                return;
            }
            mDvbSubtitleSelected = true;
            setSelectedTrack(TRACK_TYPE_TEXT, trackIndex);
            return;
        }
        boolean wasSelected = mDvbSubtitleSelected;
        mDvbSubtitleSelected = false;
        if (wasSelected) {
            mTrackSelector.setParameters(
                    mTrackSelector
                            .buildUponParameters()
                            .clearSelectionOverrides(TRACK_TYPE_TEXT)
                            .setRendererDisabled(TRACK_TYPE_TEXT, true));
            mTrackSelectorParameters = mTrackSelector.getParameters();
            mVideoEventListener.onDvbSubtitleCues(Collections.emptyList());
        }
    }

    /** Returns the number of tracks exposed by the specified renderer. */
    public int getTrackCount(int rendererIndex) {
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (mappedTrackInfo != null) {
            TrackGroupArray trackGroupArray = mappedTrackInfo.getTrackGroups(rendererIndex);
            return trackGroupArray.length;
        }
        return 0;
    }

    /** Selects a track for the specified renderer. */
    public void setSelectedTrack(int rendererIndex, int trackIndex) {
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (trackIndex >= getTrackCount(rendererIndex)) {
            return;
        }
        TrackGroupArray trackGroupArray = mappedTrackInfo.getTrackGroups(rendererIndex);
        DefaultTrackSelector.SelectionOverride override =
                new DefaultTrackSelector.SelectionOverride(trackIndex, 0);
        mTrackSelector.setParameters(
                mTrackSelector
                        .buildUponParameters()
                        .clearSelectionOverrides(rendererIndex)
                        .setRendererDisabled(rendererIndex, false)
                        .setSelectionOverride(rendererIndex, trackGroupArray, override));
        mTrackSelectorParameters = mTrackSelector.getParameters();
    }

    /**
     * Returns the index of the currently selected track for the specified renderer.
     *
     * @param rendererIndex The index of the renderer.
     * @return The selected track. A negative value or a value greater than or equal to the
     * renderer's track count indicates that the renderer is disabled.
     */
    public int getSelectedTrack(int rendererIndex) {
        TrackSelection trackSelection = mPlayer.getCurrentTrackSelections().get(rendererIndex);
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        TrackGroupArray trackGroupArray;
        if (trackSelection != null && mappedTrackInfo != null) {
            trackGroupArray = mappedTrackInfo.getTrackGroups(rendererIndex);
            return trackGroupArray.indexOf(trackSelection.getTrackGroup());
        }
        return C.INDEX_UNSET;
    }

    /**
     * Returns the format of a track.
     *
     * @param rendererIndex The index of the renderer.
     * @param trackIndex    The index of the track.
     * @return The format of the track.
     */
    public Format getTrackFormat(int rendererIndex, int trackIndex) {
        MappedTrackInfo mappedTrackInfo = mTrackSelector.getCurrentMappedTrackInfo();
        if (mappedTrackInfo != null
                && trackIndex >= 0
                && trackIndex < mappedTrackInfo.getTrackGroups(rendererIndex).length) {
            TrackGroupArray trackGroupArray = mappedTrackInfo.getTrackGroups(rendererIndex);
            TrackGroup trackGroup = trackGroupArray.get(trackIndex);
            return trackGroup.getFormat(0);
        }
        return null;
    }

    @Override
    public void onPlaybackStateChanged(@PlayerState int state) {
        updatePositionSnapshot();
        notifyStateChanged(mPlayer.getPlayWhenReady(), state);
    }

    @Override
    public void onPlayWhenReadyChanged(
            boolean playWhenReady, @Player.PlayWhenReadyChangeReason int reason) {
        notifyStateChanged(playWhenReady, mPlayer.getPlaybackState());
    }

    private void notifyStateChanged(boolean playWhenReady, @PlayerState int state) {
        if (mCallback == null) {
            return;
        }
        mCallback.onStateChanged(state);
        if (state == STATE_READY && hasVideo() && playWhenReady) {
            Format format = mPlayer.getVideoFormat();
            if (format != null) {
                mCallback.onVideoSizeChanged(
                        format.width, format.height, format.pixelWidthHeightRatio);
            }
        }
    }

    @Override
    public void onPlayerError(PlaybackException exception) {
        if (mCallback != null) {
            mCallback.onError(exception);
        }
    }

    @Override
    public void onVideoSizeChanged(VideoSize videoSize) {
        if (mCallback != null) {
            mCallback.onVideoSizeChanged(
                    videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio);
        }
    }

    @Override
    public void onRenderedFirstFrame() {
        if (mCallback != null) {
            mCallback.onRenderedFirstFrame();
        }
    }

    @Override
    public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames, long elapsedMs) {
        TunerDebug.notifyVideoFrameDrop(droppedFrames, elapsedMs);
        if (mCallback != null) {
            mCallback.onSmoothTrickplayForceStopped();
        }
    }

    /**
     * {@link DefaultRenderersFactory} whose audio sink uses the HDMI {@link AudioCapabilities}
     * tracked by the session worker, so AC-3/E-AC-3 are passed through whenever the sink
     * advertises them. Without explicit capabilities the sink detects them from the context.
     */
    private static final class TunerRenderersFactory extends DefaultRenderersFactory {
        @Nullable private final AudioCapabilities mAudioCapabilities;

        TunerRenderersFactory(Context context, @Nullable AudioCapabilities audioCapabilities) {
            super(context);
            mAudioCapabilities = audioCapabilities;
        }

        /** Smallest passthrough AudioTrack buffer, as used by the ExoPlayer v1 tuner path. */
        private static final int MIN_PASSTHROUGH_BUFFER_SIZE = 20480;

        /**
         * Sizes passthrough AudioTracks like the v1 tuner path did. Media3 derives the size from
         * the declared bitrate, which gives a 4000 byte buffer for 128 kbit/s DVB-T E-AC-3 and
         * makes the HDMI passthrough track underrun constantly. Sizing for the codec's maximum
         * rate (~192 KB) is too much: the track then doesn't start before Media3's stuck-player
         * timeout. Media3 picks that maximum when the bitrate is unknown, as for recordings,
         * whose saved formats carry none, so size those like the v1 path too.
         */
        private static final DefaultAudioSink.AudioTrackBufferSizeProvider
                PASSTHROUGH_BUFFER_SIZE_PROVIDER =
                        (minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate,
                                bitrate, maxAudioTrackPlaybackSpeed) -> {
                            int v1Size =
                                    Math.max(MIN_PASSTHROUGH_BUFFER_SIZE, 2 * minBufferSizeInBytes);
                            if (outputMode == DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH
                                    && bitrate == Format.NO_VALUE) {
                                return v1Size;
                            }
                            int size =
                                    DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT
                                            .getBufferSizeInBytes(
                                                    minBufferSizeInBytes,
                                                    encoding,
                                                    outputMode,
                                                    pcmFrameSize,
                                                    sampleRate,
                                                    bitrate,
                                                    maxAudioTrackPlaybackSpeed);
                            if (outputMode != DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH) {
                                return size;
                            }
                            return Math.max(size, v1Size);
                        };

        /**
         * Lets the text renderer decode DVB subtitles itself: Media3 only does that for the
         * subtitle formats it parses during extraction, which this player's extractor doesn't.
         */
        @Override
        protected void buildTextRenderers(
                Context context,
                TextOutput output,
                Looper outputLooper,
                int extensionRendererMode,
                ArrayList<Renderer> out) {
            TextRenderer textRenderer = new TextRenderer(output, outputLooper);
            textRenderer.experimentalSetLegacyDecodingEnabled(true);
            out.add(textRenderer);
        }

        @Override
        protected AudioSink buildAudioSink(
                Context context,
                boolean enableFloatOutput,
                boolean enableAudioTrackPlaybackParams) {
            DefaultAudioSink.Builder builder =
                    new DefaultAudioSink.Builder(context)
                            .setEnableFloatOutput(enableFloatOutput)
                            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                            .setAudioTrackBufferSizeProvider(
                                    PASSTHROUGH_BUFFER_SIZE_PROVIDER);
            if (mAudioCapabilities != null) {
                builder.setAudioCapabilities(mAudioCapabilities);
            }
            return builder.build();
        }
    }
}
