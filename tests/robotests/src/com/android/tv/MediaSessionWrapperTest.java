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
 * limitations under the License
 */

package com.android.tv;

import static com.google.common.truth.Truth.assertThat;

import android.app.PendingIntent;
import android.content.Intent;

import androidx.media3.common.Player;

import com.android.tv.testing.EpgTestData;
import com.android.tv.testing.TestSingletonApp;
import com.android.tv.testing.TvRobolectricTestRunner;
import com.android.tv.testing.constants.ConfigConstants;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Tests for {@link MediaSessionWrapper}. */
@RunWith(TvRobolectricTestRunner.class)
@Config(sdk = ConfigConstants.SDK, application = TestSingletonApp.class)
public class MediaSessionWrapperTest {

    private static final int TEST_REQUEST_CODE = 1337;

    private MediaSessionWrapper mediaSessionWrapper;
    private PendingIntent pendingIntent;
    private Player player;

    @Before
    public void setUp() {
        pendingIntent =
                PendingIntent.getActivity(
                        RuntimeEnvironment.application,
                        TEST_REQUEST_CODE,
                        new Intent(),
                        PendingIntent.FLAG_IMMUTABLE);
        mediaSessionWrapper =
                new MediaSessionWrapper(RuntimeEnvironment.application, pendingIntent) {
                    @Override
                    void initMediaController() {
                        // TestSingletonApp is not an Activity, so setMediaController() can't be
                        // called.
                    }
                };
        player = mediaSessionWrapper.getPlayer();
    }

    @After
    public void tearDown() {
        mediaSessionWrapper.release();
    }

    @Test
    public void setSessionActivity() {
        assertThat(mediaSessionWrapper.getMediaSession().getSessionActivity())
                .isEqualTo(pendingIntent);
    }

    @Test
    public void setPlaybackState_true_withChannel() {
        mediaSessionWrapper.update(false, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), null);
        assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_READY);
        assertThat(player.getPlayWhenReady()).isTrue();
    }

    @Test
    public void setPlaybackState_false() {
        mediaSessionWrapper.setPlaybackState(false);
        assertThat(player.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
        assertThat(player.getPlayWhenReady()).isFalse();
    }

    @Test
    public void update_nullChannel_stops() {
        mediaSessionWrapper.update(false, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), null);
        mediaSessionWrapper.update(false, null, null);
        assertThat(player.getPlayWhenReady()).isFalse();
    }

    @Test
    public void update_channel10() {
        mediaSessionWrapper.update(false, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), null);
        assertThat(String.valueOf(player.getMediaMetadata().title)).isEqualTo("Channel TEN");
    }

    @Test
    public void update_blockedChannel10() {
        mediaSessionWrapper.update(true, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), null);
        assertThat(String.valueOf(player.getMediaMetadata().title)).isEqualTo("Channel blocked");
    }

    @Test
    public void update_channel10Program2() {
        mediaSessionWrapper.update(
                false, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), EpgTestData.PROGRAM_2);
        assertThat(String.valueOf(player.getMediaMetadata().title)).isEqualTo("Program 2");
    }

    @Test
    public void update_blockedChannel10Program2() {
        mediaSessionWrapper.update(
                true, EpgTestData.toTvChannel(EpgTestData.CHANNEL_10), EpgTestData.PROGRAM_2);
        assertThat(String.valueOf(player.getMediaMetadata().title)).isEqualTo("Channel blocked");
        // TODO(b/70559407): test async loading of images.
    }

    @Test
    public void mediaButtons_areNotAvailableAsCommands() {
        assertThat(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)).isFalse();
    }
}
