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

package com.android.tv.session;

import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

/**
 * A Media3 {@link Player} facade for playback that is rendered elsewhere (a {@code TvView}), so a
 * {@link androidx.media3.session.MediaSession} can publish it.
 *
 * <p>The owner pushes state with {@link #setPlaybackState} and {@link #setMediaItem}; commands
 * from session controllers (remote media keys, the system "now playing" UI) are forwarded to
 * {@link Controls}. {@link Player#COMMAND_SEEK_FORWARD} and {@link Player#COMMAND_SEEK_BACK} map to
 * {@link Controls#onFastForward()} and {@link Controls#onRewind()} so media keys keep their
 * trickplay meaning.
 *
 * <p>All methods must be called on the looper passed to the constructor.
 */
@OptIn(markerClass = UnstableApi.class)
public final class TvSessionPlayer extends SimpleBasePlayer {

    /** Receives commands from session controllers. Unsupported commands are never sent. */
    public interface Controls {
        default void onPrepare() {}

        default void onPlay() {}

        default void onPause() {}

        default void onSeekTo(long positionMs) {}

        default void onFastForward() {}

        default void onRewind() {}
    }

    /** Commands for a player that only publishes metadata and state. */
    public static final Commands READ_ONLY_COMMANDS =
            new Commands.Builder()
                    .addAll(
                            COMMAND_GET_CURRENT_MEDIA_ITEM,
                            COMMAND_GET_METADATA,
                            COMMAND_GET_TIMELINE)
                    .build();

    /** Commands for a player that can be controlled like a seekable recording. */
    public static final Commands PLAYBACK_COMMANDS =
            new Commands.Builder()
                    .addAll(READ_ONLY_COMMANDS)
                    .addAll(
                            COMMAND_PREPARE,
                            COMMAND_PLAY_PAUSE,
                            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                            COMMAND_SEEK_FORWARD,
                            COMMAND_SEEK_BACK)
                    .build();

    private final Commands mCommands;
    private final Controls mControls;

    private @Player.State int mPlaybackState = STATE_IDLE;
    private boolean mPlayWhenReady;
    private long mPositionMs;
    private float mSpeed = 1f;
    @Nullable private MediaItemData mMediaItemData;

    public TvSessionPlayer(Looper looper, Commands commands, Controls controls) {
        super(looper);
        mCommands = commands;
        mControls = controls;
    }

    /**
     * Updates the playback state.
     *
     * @param playbackState one of {@link Player#STATE_IDLE}, {@link Player#STATE_BUFFERING},
     *     {@link Player#STATE_READY} or {@link Player#STATE_ENDED}
     * @param playWhenReady whether playback is running (or would run once ready)
     * @param positionMs current position, or {@code 0} if unknown
     * @param speed playback speed; must be positive (rewinding is reported as {@code 1})
     */
    public void setPlaybackState(
            @Player.State int playbackState, boolean playWhenReady, long positionMs, float speed) {
        mPlaybackState = playbackState;
        mPlayWhenReady = playWhenReady;
        mPositionMs = positionMs;
        mSpeed = speed > 0 ? speed : 1f;
        invalidateState();
    }

    /**
     * Sets the item being played, or clears it with {@code null} (the player then reports {@link
     * Player#STATE_IDLE}).
     */
    public void setMediaItem(
            @Nullable String mediaId, @Nullable MediaMetadata metadata, long durationMs) {
        if (metadata == null) {
            mMediaItemData = null;
        } else {
            Object uid = mediaId != null ? mediaId : "tv";
            mMediaItemData =
                    new MediaItemData.Builder(uid)
                            .setMediaItem(
                                    new MediaItem.Builder()
                                            .setMediaId(uid.toString())
                                            .setMediaMetadata(metadata)
                                            .build())
                            .setMediaMetadata(metadata)
                            .setDurationUs(
                                    durationMs > 0 ? Util.msToUs(durationMs) : C.TIME_UNSET)
                            .setIsSeekable(mCommands.contains(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                            .build();
        }
        invalidateState();
    }

    @Override
    protected State getState() {
        State.Builder builder =
                new State.Builder()
                        .setAvailableCommands(mCommands)
                        .setPlayWhenReady(mPlayWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                        .setPlaybackParameters(new PlaybackParameters(mSpeed));
        if (mMediaItemData == null) {
            // An empty playlist may only be idle or ended.
            return builder.setPlaybackState(STATE_IDLE).build();
        }
        return builder.setPlaylist(ImmutableList.of(mMediaItemData))
                .setCurrentMediaItemIndex(0)
                .setPlaybackState(mPlaybackState)
                .setContentPositionMs(mPositionMs)
                .build();
    }

    @Override
    protected ListenableFuture<?> handlePrepare() {
        mControls.onPrepare();
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
        if (playWhenReady) {
            mControls.onPlay();
        } else {
            mControls.onPause();
        }
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSeek(
            int mediaItemIndex, long positionMs, @Player.Command int seekCommand) {
        switch (seekCommand) {
            case COMMAND_SEEK_FORWARD:
                mControls.onFastForward();
                break;
            case COMMAND_SEEK_BACK:
                mControls.onRewind();
                break;
            default:
                mControls.onSeekTo(positionMs);
                break;
        }
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleRelease() {
        return Futures.immediateVoidFuture();
    }
}
