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

package com.android.tv.tuner.tvinput;

import android.content.Context;
import android.media.tv.TvInputService.Session;

import com.android.tv.common.dagger.annotations.ApplicationContext;
import com.android.tv.tuner.tvinput.datamanager.ChannelDataManager;
import com.android.tv.tuner.tvinput.factory.TunerSessionFactory;

import javax.inject.Inject;
import javax.inject.Provider;

/** Creates {@link TunerSessionExoV2} playback sessions. */
public final class TunerSessionExoV2Factory implements TunerSessionFactory {
    private final Provider<Context> mContextProvider;
    private final Provider<TunerSessionWorkerExoV2.Factory> mWorkerFactoryProvider;
    private final Provider<TunerSessionOverlay.Factory> mOverlayFactoryProvider;

    @Inject
    TunerSessionExoV2Factory(
            @ApplicationContext Provider<Context> contextProvider,
            Provider<TunerSessionWorkerExoV2.Factory> workerFactoryProvider,
            Provider<TunerSessionOverlay.Factory> overlayFactoryProvider) {
        mContextProvider = contextProvider;
        mWorkerFactoryProvider = workerFactoryProvider;
        mOverlayFactoryProvider = overlayFactoryProvider;
    }

    @Override
    public Session create(
            ChannelDataManager channelDataManager,
            SessionReleasedCallback releasedCallback,
            SessionRecordingCallback recordingCallback) {
        return new TunerSessionExoV2(
                mContextProvider.get(),
                channelDataManager,
                releasedCallback,
                recordingCallback,
                mWorkerFactoryProvider.get(),
                mOverlayFactoryProvider.get());
    }
}
