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

package com.android.tv.data.epg;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.work.ListenableWorker;
import androidx.work.WorkerParameters;

import com.android.tv.Starter;
import com.android.tv.common.dagger.android.AndroidInjection;
import com.android.tv.data.ChannelDataManager;

import com.google.common.util.concurrent.ListenableFuture;

import javax.inject.Inject;

/** Periodically fetches EPG data, scheduled by {@link EpgFetcher#startRoutineService()}. */
public class EpgFetchWorker extends ListenableWorker {
    @Inject EpgFetcher mEpgFetcher;
    @Inject ChannelDataManager mChannelDataManager;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    public EpgFetchWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        AndroidInjection.inject(this, context);
    }

    /** Called on the main thread. */
    @NonNull
    @Override
    public ListenableFuture<Result> startWork() {
        Starter.start(getApplicationContext());
        return CallbackToFutureAdapter.getFuture(
                completer -> {
                    if (!mChannelDataManager.isDbLoadFinished()) {
                        mChannelDataManager.addListener(
                                new ChannelDataManager.Listener() {
                                    @Override
                                    public void onLoadFinished() {
                                        mChannelDataManager.removeListener(this);
                                        startFetch(completer);
                                    }

                                    @Override
                                    public void onChannelListUpdated() {}

                                    @Override
                                    public void onChannelBrowsableChanged() {}
                                });
                    } else {
                        startFetch(completer);
                    }
                    return "EpgFetchWorker";
                });
    }

    private void startFetch(CallbackToFutureAdapter.Completer<Result> completer) {
        boolean started =
                mEpgFetcher.executeFetchTaskIfPossible(
                        retry -> completer.set(retry ? Result.retry() : Result.success()));
        if (!started) {
            completer.set(Result.success());
        }
    }

    @Override
    public void onStopped() {
        // May be called on a background thread; the fetcher must be used on the main thread.
        mMainHandler.post(() -> mEpgFetcher.stopFetchingJob());
    }
}
