/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tv.tuner.modules;

import com.android.tv.tuner.cc.CaptionTrackRenderer;
import com.android.tv.tuner.cc.CaptionWindowLayout;
import com.android.tv.tuner.player.ExoPlayerSampleExtractor;
import com.android.tv.tuner.player.FileSampleExtractor;
import com.android.tv.tuner.player.MpegTsSampleExtractor;
import com.android.tv.tuner.player.MpegTsSampleExtractor.FactoryImpl;
import com.android.tv.tuner.player.buffer.RecordingSampleBuffer;
import com.android.tv.tuner.player.buffer.SampleChunkIoHelper;
import com.android.tv.tuner.source.TunerSourceModule;
import com.android.tv.tuner.tvinput.TunerRecordingSessionFactoryImpl;
import com.android.tv.tuner.tvinput.TunerRecordingSessionWorker;
import com.android.tv.tuner.tvinput.TunerSessionFactoryImpl;
import com.android.tv.tuner.tvinput.TunerSessionOverlay;
import com.android.tv.tuner.tvinput.TunerSessionWorker;
import com.android.tv.tuner.tvinput.factory.TunerRecordingSessionFactory;
import com.android.tv.tuner.tvinput.factory.TunerSessionFactory;

import dagger.Binds;
import dagger.Module;

/** Dagger module for TV Tuners. */
@Module(includes = {TunerSingletonsModule.class, TunerSourceModule.class})
public abstract class TunerModule {

    @Binds
    abstract TunerSessionFactory tunerSessionFactory(
            TunerSessionFactoryImpl tunerSessionFactory);

    @Binds
    abstract TunerRecordingSessionFactory tunerRecordingSessionFactory(
            TunerRecordingSessionFactoryImpl tunerRecordingSessionFactoryImpl);

    @Binds
    abstract MpegTsSampleExtractor.Factory mpegTsSampleExtractorFactory(
            MpegTsSampleExtractor.FactoryImpl mpegTsSampleExtractorFactory);
}
