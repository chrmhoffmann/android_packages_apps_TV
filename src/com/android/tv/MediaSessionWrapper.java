/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.tv;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.session.MediaController;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;

import com.android.tv.common.util.BackgroundTask;
import com.android.tv.data.api.Channel;
import com.android.tv.data.api.Program;
import com.android.tv.session.TvSessionPlayer;
import com.android.tv.util.Utils;
import com.android.tv.util.images.ImageLoader;

import java.io.ByteArrayOutputStream;

/**
 * Publishes the channel or program being watched in Live TV as a Media3 {@link MediaSession}, so it
 * shows up as the system "now playing" item. Media buttons are consumed and not handed to other
 * apps. Must be used on the main thread.
 */
class MediaSessionWrapper {
    private static final String MEDIA_SESSION_TAG = "com.android.tv.mediasession";

    private final Context mContext;
    private final TvSessionPlayer mPlayer;
    private final MediaSession mMediaSession;
    private final int mNowPlayingCardWidth;
    private final int mNowPlayingCardHeight;
    @Nullable private String mTitle;

    MediaSessionWrapper(Context context, PendingIntent pendingIntent) {
        mContext = context;
        mPlayer =
                new TvSessionPlayer(
                        Looper.getMainLooper(),
                        TvSessionPlayer.READ_ONLY_COMMANDS,
                        new TvSessionPlayer.Controls() {});
        mMediaSession =
                new MediaSession.Builder(context, mPlayer)
                        .setId(MEDIA_SESSION_TAG)
                        .setSessionActivity(pendingIntent)
                        .setCallback(
                                new MediaSession.Callback() {
                                    @Override
                                    public boolean onMediaButtonEvent(
                                            MediaSession session,
                                            MediaSession.ControllerInfo controllerInfo,
                                            android.content.Intent intent) {
                                        // Consume media buttons here; don't send them to other
                                        // apps.
                                        return true;
                                    }
                                })
                        .build();
        initMediaController();
        mNowPlayingCardWidth =
                mContext.getResources().getDimensionPixelSize(R.dimen.notif_card_img_max_width);
        mNowPlayingCardHeight =
                mContext.getResources().getDimensionPixelSize(R.dimen.notif_card_img_height);
    }

    void setPlaybackState(boolean isPlaying) {
        mPlayer.setPlaybackState(
                isPlaying ? Player.STATE_READY : Player.STATE_IDLE,
                /* playWhenReady= */ isPlaying,
                /* positionMs= */ 0,
                /* speed= */ 1f);
    }

    void update(boolean blocked, Channel currentChannel, Program currentProgram) {
        if (currentChannel == null) {
            setPlaybackState(false);
            return;
        }

        // If the channel is blocked, display a lock and a short text on the Now Playing Card
        if (blocked) {
            updateMediaMetadata(
                    mContext.getResources().getString(R.string.channel_banner_locked_channel_title),
                    R.drawable.ic_message_lock_preview);
            setPlaybackState(true);
            return;
        }

        String cardTitleText = null;
        String posterArtUri = null;
        if (currentProgram != null) {
            cardTitleText = currentProgram.getTitle();
            posterArtUri = currentProgram.getPosterArtUri();
        }
        if (TextUtils.isEmpty(cardTitleText)) {
            cardTitleText = getChannelName(currentChannel);
        }
        updateMediaMetadata(cardTitleText, (byte[]) null);
        if (posterArtUri == null) {
            posterArtUri = TvContract.buildChannelLogoUri(currentChannel.getId()).toString();
        }
        updatePosterArt(currentChannel, currentProgram, cardTitleText, null, posterArtUri);
        setPlaybackState(true);
    }

    void release() {
        mMediaSession.release();
        mPlayer.release();
    }

    private String getChannelName(Channel channel) {
        if (channel.isPassthrough()) {
            TvInputInfo input =
                    TvSingletons.getSingletons(mContext)
                            .getTvInputManagerHelper()
                            .getTvInputInfo(channel.getInputId());
            return Utils.loadLabel(mContext, input);
        } else {
            return channel.getDisplayName();
        }
    }

    private void updatePosterArt(
            Channel currentChannel,
            Program currentProgram,
            String cardTitleText,
            @Nullable Bitmap posterArt,
            @Nullable String posterArtUri) {
        if (posterArt != null) {
            updateMediaMetadata(cardTitleText, posterArt);
        } else if (posterArtUri != null) {
            ImageLoader.loadBitmap(
                    mContext,
                    posterArtUri,
                    mNowPlayingCardWidth,
                    mNowPlayingCardHeight,
                    new ProgramPosterArtCallback(
                            this, currentChannel, currentProgram, cardTitleText));
        } else {
            updateMediaMetadata(cardTitleText, R.drawable.default_now_card);
        }
    }

    private void updateMediaMetadata(final String title, final Bitmap posterArt) {
        // Publish the title right away; the artwork follows once encoded.
        updateMediaMetadata(title, (byte[]) null);
        new BackgroundTask<Void, Void, byte[]>() {
            @Override
            protected byte[] doInBackground(Void... arg0) {
                return toArtworkData(posterArt);
            }

            @Override
            protected void onPostExecute(byte[] artworkData) {
                if (TextUtils.equals(title, mTitle)) {
                    updateMediaMetadata(title, artworkData);
                }
            }
        }.execute();
    }

    private void updateMediaMetadata(final String title, final int imageResId) {
        // Publish the title right away; the artwork follows once encoded.
        updateMediaMetadata(title, (byte[]) null);
        new BackgroundTask<Void, Void, byte[]>() {
            @Override
            protected byte[] doInBackground(Void... arg0) {
                return toArtworkData(
                        BitmapFactory.decodeResource(mContext.getResources(), imageResId));
            }

            @Override
            protected void onPostExecute(byte[] artworkData) {
                if (TextUtils.equals(title, mTitle)) {
                    updateMediaMetadata(title, artworkData);
                }
            }
        }.execute();
    }

    private void updateMediaMetadata(String title, @Nullable byte[] artworkData) {
        mTitle = title;
        MediaMetadata.Builder builder = new MediaMetadata.Builder().setTitle(title);
        if (artworkData != null) {
            builder.setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER);
        }
        mPlayer.setMediaItem(/* mediaId= */ null, builder.build(), /* durationMs= */ 0);
    }

    /** Encodes artwork for {@link MediaMetadata}; may be called on a background thread. */
    @Nullable
    static byte[] toArtworkData(@Nullable Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, /* quality= */ 100, out);
        return out.toByteArray();
    }

    @VisibleForTesting
    TvSessionPlayer getPlayer() {
        return mPlayer;
    }

    @VisibleForTesting
    MediaSession getMediaSession() {
        return mMediaSession;
    }

    /** Routes the activity's media keys and volume to this session. */
    @VisibleForTesting
    void initMediaController() {
        ((Activity) mContext)
                .setMediaController(
                        new MediaController(mContext, mMediaSession.getPlatformToken()));
    }

    private static class ProgramPosterArtCallback
            extends ImageLoader.ImageLoaderCallback<MediaSessionWrapper> {
        private final Channel mChannel;
        private final Program mProgram;
        private final String mCardTitleText;

        ProgramPosterArtCallback(
                MediaSessionWrapper sessionWrapper,
                Channel channel,
                Program program,
                String cardTitleText) {
            super(sessionWrapper);
            mChannel = channel;
            mProgram = program;
            mCardTitleText = cardTitleText;
        }

        @Override
        public void onBitmapLoaded(MediaSessionWrapper sessionWrapper, @Nullable Bitmap posterArt) {
            if (((MainActivity) sessionWrapper.mContext).isNowPlayingProgram(mChannel, mProgram)) {
                sessionWrapper.updatePosterArt(mChannel, mProgram, mCardTitleText, posterArt, null);
            }
        }
    }
}
