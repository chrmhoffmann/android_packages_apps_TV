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

package com.android.tv.common;

import android.app.Application;
import android.content.Context;
import android.os.StrictMode;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.Configuration;

import com.android.tv.common.dagger.android.AndroidInjector;
import com.android.tv.common.dagger.android.DispatchingAndroidInjector;
import com.android.tv.common.dagger.android.HasAndroidInjector;
import com.android.tv.common.dev.DeveloperPreferences;
import com.android.tv.common.feature.CommonFeatures;
import com.android.tv.common.recording.RecordingStorageStatusManager;
import com.android.tv.common.util.Clock;
import com.android.tv.common.util.CommonUtils;
import com.android.tv.common.util.Debug;

import dagger.Lazy;

import javax.inject.Inject;

/** The base application class for TV applications. */
public abstract class BaseApplication extends Application
        implements BaseSingletons, HasAndroidInjector, Configuration.Provider {
    @Inject DispatchingAndroidInjector<Object> mAndroidInjector;
    private volatile boolean mInjected;
    @Inject Lazy<RecordingStorageStatusManager> mRecordingStorageStatusManager;

    /**
     * An instance of {@link BaseSingletons}. Note that this can be set directly only for the test
     * purpose.
     */
    @VisibleForTesting public static BaseSingletons sSingletons;

    /** Returns the {@link BaseSingletons} using the application context. */
    public static BaseSingletons getSingletons(Context context) {
        // STOP-SHIP: changing the method to protected once the Tuner application is created.
        // No need to be "synchronized" because this doesn't create any instance.
        if (sSingletons == null) {
            sSingletons = (BaseSingletons) context.getApplicationContext();
        }
        return sSingletons;
    }

    /** Returns the application component, which injects this application. */
    protected abstract AndroidInjector<? extends BaseApplication> applicationInjector();

    @Override
    public void onCreate() {
        super.onCreate();
        injectIfNecessary();
        Debug.getTimer(Debug.TAG_START_UP_TIMER).start();
        Debug.getTimer(Debug.TAG_START_UP_TIMER)
                .log("Start " + this.getClass().getSimpleName() + ".onCreate");
        CommonPreferences.initialize(this);

        // Only set StrictMode for ENG builds because the build server only produces userdebug
        // builds.
        if (BuildConfig.ENG && DeveloperPreferences.ALLOW_STRICT_MODE.get(this)) {
            StrictMode.ThreadPolicy.Builder threadPolicyBuilder =
                    new StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog();
            // TODO(b/69565157): Turn penaltyDeath on for VMPolicy when tests are fixed.
            // TODO(b/120840665): Restore detecting untagged network sockets
            StrictMode.VmPolicy.Builder vmPolicyBuilder =
                    new StrictMode.VmPolicy.Builder()
                            .detectActivityLeaks()
                            .detectLeakedClosableObjects()
                            .detectLeakedRegistrationObjects()
                            .detectFileUriExposure()
                            .detectContentUriWithoutPermission()
                            .penaltyLog();

            if (!CommonUtils.isRunningInTest()) {
                threadPolicyBuilder.penaltyDialog();
            }
            StrictMode.setThreadPolicy(threadPolicyBuilder.build());
            StrictMode.setVmPolicy(vmPolicyBuilder.build());
        }
        if (CommonFeatures.DVR.isEnabled(this)) {
            getRecordingStorageStatusManager();
        }
    }

    @Override
    public AndroidInjector<Object> androidInjector() {
        // Content providers are created and injected before Application#onCreate().
        injectIfNecessary();
        return mAndroidInjector;
    }

    @SuppressWarnings("unchecked")
    private void injectIfNecessary() {
        if (!mInjected) {
            synchronized (this) {
                if (!mInjected) {
                    ((AndroidInjector<BaseApplication>) applicationInjector()).inject(this);
                    if (mAndroidInjector == null) {
                        throw new IllegalStateException(
                                "The application component did not inject " + getClass());
                    }
                    mInjected = true;
                }
            }
        }
    }

    /**
     * Lets WorkManager initialize on demand in every process. The androidx-startup provider only
     * runs in the default process, but tuner TV input services run in their own process.
     */
    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder().setDefaultProcessName(getPackageName()).build();
    }

    @Override
    public Clock getClock() {
        return Clock.SYSTEM;
    }

    /** Returns {@link RecordingStorageStatusManager}. */
    @Override
    public RecordingStorageStatusManager getRecordingStorageStatusManager() {
        return mRecordingStorageStatusManager.get();
    }
}
