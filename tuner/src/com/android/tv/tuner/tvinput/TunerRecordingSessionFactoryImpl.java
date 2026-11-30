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
import android.media.tv.TvInputService.RecordingSession;

import com.android.tv.common.dagger.annotations.ApplicationContext;
import com.android.tv.tuner.tvinput.datamanager.ChannelDataManager;
import com.android.tv.tuner.tvinput.factory.TunerRecordingSessionFactory;

import javax.inject.Inject;
import javax.inject.Provider;

/** Creates {@link TunerRecordingSession} recording sessions. */
public final class TunerRecordingSessionFactoryImpl implements TunerRecordingSessionFactory {
    private final Provider<Context> mContextProvider;
    private final Provider<TunerRecordingSessionWorker.Factory> mWorkerFactoryProvider;

    @Inject
    TunerRecordingSessionFactoryImpl(
            @ApplicationContext Provider<Context> contextProvider,
            Provider<TunerRecordingSessionWorker.Factory> workerFactoryProvider) {
        mContextProvider = contextProvider;
        mWorkerFactoryProvider = workerFactoryProvider;
    }

    @Override
    public RecordingSession create(
            String inputId,
            RecordingSessionReleasedCallback releasedCallback,
            ChannelDataManager channelDataManager) {
        return new TunerRecordingSession(
                mContextProvider.get(),
                inputId,
                releasedCallback,
                channelDataManager,
                mWorkerFactoryProvider.get());
    }
}
