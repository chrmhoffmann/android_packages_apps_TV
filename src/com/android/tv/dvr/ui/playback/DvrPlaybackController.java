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

package com.android.tv.dvr.ui.playback;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;

import com.android.tv.R;
import com.android.tv.TvSingletons;
import com.android.tv.common.util.BackgroundTask;
import com.android.tv.data.ChannelDataManager;
import com.android.tv.data.api.Channel;
import com.android.tv.dvr.DvrWatchedPositionManager;
import com.android.tv.dvr.data.RecordedProgram;
import com.android.tv.session.TvSessionPlayer;
import com.android.tv.util.TimeShiftUtils;
import com.android.tv.util.Utils;
import com.android.tv.util.images.ImageLoader;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Controls DVR playback for the in-app UI and publishes it as a Media3 {@link MediaSession}.
 *
 * <p>The playback controls UI calls the transport methods ({@link #play()}, {@link
 * #fastForward()}, ...) directly and observes {@link Listener}. Session controllers (remote media
 * keys, the system "now playing" UI) reach the same methods through {@link TvSessionPlayer}.
 * Playback states are the {@link PlaybackState} constants reported by {@link DvrPlayer}.
 */
class DvrPlaybackController {

    /** Observes playback state and metadata changes. */
    interface Listener {
        /**
         * @param state a {@link PlaybackState} state constant
         * @param positionMs current playback position
         * @param speedLevel trickplay speed level while fast forwarding or rewinding
         */
        void onPlaybackStateChanged(int state, long positionMs, int speedLevel);

        void onMetadataChanged(String title, @Nullable String subtitle);
    }

    private int mNowPlayingCardWidth;
    private int mNowPlayingCardHeight;
    private int mSpeedLevel;
    private long mProgramDurationMs;
    private String mTitle = "";
    @Nullable private String mSubtitle;

    private Activity mActivity;
    private DvrPlayer mDvrPlayer;
    private TvSessionPlayer mSessionPlayer;
    private MediaSession mMediaSession;
    private final List<Listener> mListeners = new ArrayList<>();
    private final DvrWatchedPositionManager mDvrWatchedPositionManager;
    private final ChannelDataManager mChannelDataManager;

    public DvrPlaybackController(
            Activity activity,
            String mediaSessionTag,
            DvrPlayer dvrPlayer,
            DvrPlaybackOverlayFragment overlayFragment) {
        mActivity = activity;
        mDvrPlayer = dvrPlayer;
        mDvrWatchedPositionManager =
                TvSingletons.getSingletons(activity).getDvrWatchedPositionManager();
        mChannelDataManager = TvSingletons.getSingletons(activity).getChannelDataManager();
        mDvrPlayer.setCallback(
                new DvrPlayer.DvrPlayerCallback() {
                    @Override
                    public void onPlaybackStateChanged(int playbackState, int playbackSpeed) {
                        updateMediaSessionPlaybackState();
                    }

                    @Override
                    public void onPlaybackPositionChanged(long positionMs) {
                        updateMediaSessionPlaybackState();
                        if (getProgram().isPartial()) {
                            overlayFragment.updateProgress();
                        }
                        if (mDvrPlayer.isPlaybackPrepared()) {
                            mDvrWatchedPositionManager.setWatchedPosition(
                                    mDvrPlayer.getProgram().getId(), positionMs);
                        }
                    }

                    @Override
                    public void onPlaybackEnded() {
                        // TODO: Deal with watched over recordings in DVR library
                        RecordedProgram nextEpisode =
                                overlayFragment.getNextEpisode(mDvrPlayer.getProgram());
                        if (nextEpisode == null) {
                            mDvrPlayer.reset();
                            mActivity.finish();
                        } else {
                            Intent intent = new Intent(activity, DvrPlaybackActivity.class);
                            intent.putExtra(
                                    Utils.EXTRA_KEY_RECORDED_PROGRAM_ID, nextEpisode.getId());
                            mActivity.startActivity(intent);
                        }
                    }

                    @Override
                    public void onPlaybackResume() {
                        overlayFragment.onPlaybackResume();
                    }
                });
        initializeMediaSession(mediaSessionTag);
    }

    void addListener(Listener listener) {
        mListeners.add(listener);
        listener.onMetadataChanged(mTitle, mSubtitle);
        listener.onPlaybackStateChanged(
                mDvrPlayer.getPlaybackState(), mDvrPlayer.getPlaybackPosition(), mSpeedLevel);
    }

    void removeListener(Listener listener) {
        mListeners.remove(listener);
    }

    public void release() {
        mListeners.clear();
        if (mDvrPlayer != null) {
            mDvrPlayer.reset();
        }
        if (mMediaSession != null) {
            mMediaSession.release();
            mMediaSession = null;
            mSessionPlayer.release();
        }
    }

    public void updateMediaSessionPlaybackState() {
        int state = mDvrPlayer.getPlaybackState();
        long positionMs = mDvrPlayer.getPlaybackPosition();
        if (mSessionPlayer != null) {
            mSessionPlayer.setPlaybackState(
                    toPlayerState(state),
                    isRunning(state),
                    positionMs,
                    state == PlaybackState.STATE_FAST_FORWARDING
                            ? TimeShiftUtils.getPlaybackSpeed(mSpeedLevel, mProgramDurationMs)
                            : 1f);
        }
        for (Listener listener : new ArrayList<>(mListeners)) {
            listener.onPlaybackStateChanged(state, positionMs, mSpeedLevel);
        }
    }

    public void setupPlayback(RecordedProgram program, long seekPositionMs) {
        if (program != null) {
            mDvrPlayer.setProgram(program, seekPositionMs);
            setupMediaSession(program);
        } else {
            mDvrPlayer.reset();
            mSessionPlayer.setMediaItem(null, null, 0);
        }
    }

    public RecordedProgram getProgram() {
        return mDvrPlayer.getProgram();
    }

    public boolean isCurrentProgram(RecordedProgram program) {
        return program != null && program.equals(getProgram());
    }

    public int getPlaybackState() {
        return mDvrPlayer.getPlaybackState();
    }

    public DvrPlayer getDvrPlayer() {
        return mDvrPlayer;
    }

    long getPlaybackPosition() {
        return mDvrPlayer.getPlaybackPosition();
    }

    long getDurationMs() {
        return mProgramDurationMs;
    }

    // Transport controls, used by the playback UI and by session controllers.

    void prepare() {
        if (!mDvrPlayer.isPlaybackPrepared()) {
            mDvrPlayer.prepare(true);
        }
    }

    void play() {
        if (mDvrPlayer.isPlaybackPrepared()) {
            mDvrPlayer.play();
        }
    }

    void pause() {
        if (mDvrPlayer.isPlaybackPrepared()) {
            mDvrPlayer.pause();
        }
    }

    void fastForward() {
        if (!mDvrPlayer.isPlaybackPrepared()) {
            return;
        }
        if (mDvrPlayer.getPlaybackState() == PlaybackState.STATE_FAST_FORWARDING) {
            if (mSpeedLevel < TimeShiftUtils.MAX_SPEED_LEVEL) {
                mSpeedLevel++;
            } else {
                return;
            }
        } else {
            mSpeedLevel = 0;
        }
        mDvrPlayer.fastForward(TimeShiftUtils.getPlaybackSpeed(mSpeedLevel, mProgramDurationMs));
    }

    void rewind() {
        if (!mDvrPlayer.isPlaybackPrepared()) {
            return;
        }
        if (mDvrPlayer.getPlaybackState() == PlaybackState.STATE_REWINDING) {
            if (mSpeedLevel < TimeShiftUtils.MAX_SPEED_LEVEL) {
                mSpeedLevel++;
            } else {
                return;
            }
        } else {
            mSpeedLevel = 0;
        }
        mDvrPlayer.rewind(TimeShiftUtils.getPlaybackSpeed(mSpeedLevel, mProgramDurationMs));
    }

    void seekTo(long positionMs) {
        if (mDvrPlayer.isPlaybackPrepared()) {
            mDvrPlayer.seekTo(positionMs);
        }
    }

    private static @Player.State int toPlayerState(int state) {
        switch (state) {
            case PlaybackState.STATE_CONNECTING:
                return Player.STATE_BUFFERING;
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_PAUSED:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
                return Player.STATE_READY;
            case PlaybackState.STATE_NONE:
            default:
                return Player.STATE_IDLE;
        }
    }

    private static boolean isRunning(int state) {
        return state == PlaybackState.STATE_PLAYING
                || state == PlaybackState.STATE_FAST_FORWARDING
                || state == PlaybackState.STATE_REWINDING;
    }

    private void initializeMediaSession(String mediaSessionTag) {
        mSessionPlayer =
                new TvSessionPlayer(
                        Looper.getMainLooper(),
                        TvSessionPlayer.PLAYBACK_COMMANDS,
                        new TvSessionPlayer.Controls() {
                            @Override
                            public void onPrepare() {
                                prepare();
                            }

                            @Override
                            public void onPlay() {
                                play();
                            }

                            @Override
                            public void onPause() {
                                pause();
                            }

                            @Override
                            public void onSeekTo(long positionMs) {
                                seekTo(positionMs);
                            }

                            @Override
                            public void onFastForward() {
                                fastForward();
                            }

                            @Override
                            public void onRewind() {
                                rewind();
                            }
                        });
        mMediaSession =
                new MediaSession.Builder(mActivity, mSessionPlayer).setId(mediaSessionTag).build();
        mNowPlayingCardWidth =
                mActivity.getResources().getDimensionPixelSize(R.dimen.notif_card_img_max_width);
        mNowPlayingCardHeight =
                mActivity.getResources().getDimensionPixelSize(R.dimen.notif_card_img_height);
        // Route the activity's media keys and volume to the session.
        mActivity.setMediaController(
                new MediaController(mActivity, mMediaSession.getPlatformToken()));
        updateMediaSessionPlaybackState();
    }

    private void setupMediaSession(RecordedProgram program) {
        mProgramDurationMs = program.getDurationMillis();
        String cardTitleText = program.getTitle();
        if (TextUtils.isEmpty(cardTitleText)) {
            Channel channel = mChannelDataManager.getChannel(program.getChannelId());
            cardTitleText =
                    (channel != null)
                            ? channel.getDisplayName()
                            : mActivity.getString(R.string.no_program_information);
        }
        final MediaMetadata currentMetadata =
                updateMetadataTextInfo(
                        program.getId(),
                        cardTitleText,
                        program.getDescription(),
                        mProgramDurationMs);
        String posterArtUri = program.getPosterArtUri();
        if (posterArtUri == null) {
            posterArtUri = TvContract.buildChannelLogoUri(program.getChannelId()).toString();
        }
        updatePosterArt(program, currentMetadata, null, posterArtUri);
    }

    private void updatePosterArt(
            RecordedProgram program,
            MediaMetadata currentMetadata,
            @Nullable Bitmap posterArt,
            @Nullable String posterArtUri) {
        if (posterArt != null) {
            updateMetadataImageInfo(program, currentMetadata, posterArt, 0);
        } else if (posterArtUri != null) {
            ImageLoader.loadBitmap(
                    mActivity,
                    posterArtUri,
                    mNowPlayingCardWidth,
                    mNowPlayingCardHeight,
                    new ProgramPosterArtCallback(mActivity, program, currentMetadata));
        } else {
            updateMetadataImageInfo(program, currentMetadata, null, R.drawable.default_now_card);
        }
    }

    private class ProgramPosterArtCallback extends ImageLoader.ImageLoaderCallback<Activity> {
        private final RecordedProgram mRecordedProgram;
        private final MediaMetadata mCurrentMetadata;

        public ProgramPosterArtCallback(
                Activity activity, RecordedProgram program, MediaMetadata metadata) {
            super(activity);
            mRecordedProgram = program;
            mCurrentMetadata = metadata;
        }

        @Override
        public void onBitmapLoaded(Activity activity, @Nullable Bitmap posterArt) {
            if (isCurrentProgram(mRecordedProgram)) {
                updatePosterArt(mRecordedProgram, mCurrentMetadata, posterArt, null);
            }
        }
    }

    private MediaMetadata updateMetadataTextInfo(
            final long programId, final String title, final String subtitle, final long duration) {
        MediaMetadata metadata =
                new MediaMetadata.Builder()
                        .setTitle(title)
                        .setDisplayTitle(title)
                        .setSubtitle(subtitle)
                        .setDurationMs(duration)
                        .build();
        mTitle = title;
        mSubtitle = subtitle;
        setMetadata(programId, metadata);
        for (Listener listener : new ArrayList<>(mListeners)) {
            listener.onMetadataChanged(title, subtitle);
        }
        return metadata;
    }

    private void setMetadata(long programId, MediaMetadata metadata) {
        if (mSessionPlayer != null) {
            mSessionPlayer.setMediaItem(Long.toString(programId), metadata, mProgramDurationMs);
        }
    }

    private void updateMetadataImageInfo(
            final RecordedProgram program,
            final MediaMetadata currentMetadata,
            @Nullable final Bitmap posterArt,
            final int imageResId) {
        if (mMediaSession == null || (posterArt == null && imageResId == 0)) {
            return;
        }
        // Decode and encode the artwork off the main thread; the session is updated on it.
        new BackgroundTask<Void, Void, byte[]>() {
            @Override
            protected byte[] doInBackground(Void... arg0) {
                Bitmap bitmap =
                        posterArt != null
                                ? posterArt
                                : BitmapFactory.decodeResource(
                                        mActivity.getResources(), imageResId);
                return toArtworkData(bitmap);
            }

            @Override
            protected void onPostExecute(byte[] artworkData) {
                if (mMediaSession != null && artworkData != null && isCurrentProgram(program)) {
                    setMetadata(
                            program.getId(),
                            currentMetadata
                                    .buildUpon()
                                    .setArtworkData(
                                            artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                                    .build());
                }
            }
        }.execute();
    }

    @Nullable
    private static byte[] toArtworkData(@Nullable Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, /* quality= */ 100, out);
        return out.toByteArray();
    }
}
