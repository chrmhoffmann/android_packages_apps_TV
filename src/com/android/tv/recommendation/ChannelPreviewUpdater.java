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

package com.android.tv.recommendation;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ListenableWorker;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.WorkerParameters;
import com.android.tv.common.util.JobCompletionCallback;
import com.android.tv.common.util.LegacyJobs;
import com.google.common.util.concurrent.ListenableFuture;
import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.tvprovider.media.tv.TvContractCompat;

import com.android.tv.Starter;
import com.android.tv.TvSingletons;
import com.android.tv.common.util.BackgroundTask;
import com.android.tv.data.PreviewDataManager;
import com.android.tv.data.PreviewProgramContent;
import com.android.tv.data.api.Channel;
import com.android.tv.data.api.Program;
import com.android.tv.parental.ParentalControlSettings;
import com.android.tv.util.Utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Class for updating the preview programs for {@link Channel}. */
public class ChannelPreviewUpdater {
    private static final String TAG = "ChannelPreviewUpdater";
    private static final boolean DEBUG = false;

    private static final String UPDATE_PREVIEW_PROGRAMS_WORK_NAME = "update_preview_programs";
    // The JobScheduler job used before WorkManager; canceled so it doesn't linger after updates.
    private static final int LEGACY_UPDATE_PREVIEW_PROGRAMS_JOB_ID = 1000001;
    private static final String LEGACY_UPDATE_SERVICE_CLASS =
            "com.android.tv.recommendation.ChannelPreviewUpdater$ChannelPreviewUpdateService";
    private static final long ROUTINE_INTERVAL_MS = TimeUnit.MINUTES.toMillis(10);
    // The left time of a program should meet the threshold so that it could be recommended.
    private static final long RECOMMENDATION_THRESHOLD_LEFT_TIME_MS = TimeUnit.MINUTES.toMillis(10);
    private static final int RECOMMENDATION_THRESHOLD_PROGRESS = 90; // 90%
    private static final int RECOMMENDATION_COUNT = 6;
    private static final int MIN_COUNT_TO_ADD_ROW = 4;

    private static ChannelPreviewUpdater sChannelPreviewUpdater;

    /** Creates and returns the {@link ChannelPreviewUpdater}. */
    public static ChannelPreviewUpdater getInstance(Context context) {
        if (sChannelPreviewUpdater == null) {
            sChannelPreviewUpdater = new ChannelPreviewUpdater(context.getApplicationContext());
        }
        return sChannelPreviewUpdater;
    }

    private final Context mContext;
    private final Recommender mRecommender;
    private final PreviewDataManager mPreviewDataManager;
    @Nullable private JobCompletionCallback mJobCompletion;

    private final ParentalControlSettings mParentalControlSettings;

    private boolean mNeedUpdateAfterRecommenderReady = false;

    private Recommender.Listener mRecommenderListener =
            new Recommender.Listener() {
                @Override
                public void onRecommenderReady() {
                    if (mNeedUpdateAfterRecommenderReady) {
                        if (DEBUG) Log.d(TAG, "Recommender is ready");
                        updatePreviewDataForChannelsImmediately();
                        mNeedUpdateAfterRecommenderReady = false;
                    }
                }

                @Override
                public void onRecommendationChanged() {
                    updatePreviewDataForChannelsImmediately();
                }
            };

    private ChannelPreviewUpdater(Context context) {
        mContext = context;
        mRecommender = new Recommender(context, mRecommenderListener, true);
        mRecommender.registerEvaluator(new RandomEvaluator(), 0.1, 0.1);
        mRecommender.registerEvaluator(new FavoriteChannelEvaluator(), 0.5, 0.5);
        mRecommender.registerEvaluator(new RoutineWatchEvaluator(), 1.0, 1.0);
        TvSingletons tvSingleton = TvSingletons.getSingletons(context);
        mPreviewDataManager = tvSingleton.getPreviewDataManager();
        mParentalControlSettings =
                tvSingleton.getTvInputManagerHelper().getParentalControlSettings();
    }

    /** Starts the routine service for updating the preview programs. */
    public void startRoutineService() {
        LegacyJobs.cancel(
                mContext, LEGACY_UPDATE_PREVIEW_PROGRAMS_JOB_ID, LEGACY_UPDATE_SERVICE_CLASS);
        // WorkManager raises intervals below 15 minutes to 15 minutes, as JobScheduler did.
        PeriodicWorkRequest request =
                new PeriodicWorkRequest.Builder(
                                ChannelPreviewUpdateWorker.class,
                                ROUTINE_INTERVAL_MS,
                                TimeUnit.MILLISECONDS)
                        .build();
        WorkManager.getInstance(mContext)
                .enqueueUniquePeriodicWork(
                        UPDATE_PREVIEW_PROGRAMS_WORK_NAME,
                        ExistingPeriodicWorkPolicy.KEEP,
                        request);
    }

    /** Called when {@link ChannelPreviewUpdateWorker} is started. */
    void onStartJob(JobCompletionCallback completion) {
        if (DEBUG) Log.d(TAG, "onStartJob");
        mJobCompletion = completion;
        updatePreviewDataForChannelsImmediately();
    }

    /** Updates the preview programs table. */
    public void updatePreviewDataForChannelsImmediately() {
        if (!mRecommender.isReady()) {
            mNeedUpdateAfterRecommenderReady = true;
            return;
        }

        if (!mPreviewDataManager.isLoadFinished()) {
            mPreviewDataManager.addListener(
                    new PreviewDataManager.PreviewDataListener() {
                        @Override
                        public void onPreviewDataLoadFinished() {
                            mPreviewDataManager.removeListener(this);
                            updatePreviewDataForChannels();
                        }

                        @Override
                        public void onPreviewDataUpdateFinished() {}
                    });
            return;
        }
        updatePreviewDataForChannels();
    }

    /** Called when {@link ChannelPreviewUpdateWorker} is stopped. */
    void onStopJob() {
        if (DEBUG) Log.d(TAG, "onStopJob");
        mJobCompletion = null;
    }

    private void finishJob() {
        if (mJobCompletion != null) {
            JobCompletionCallback completion = mJobCompletion;
            mJobCompletion = null;
            completion.onJobFinished(false);
        }
    }

    private void updatePreviewDataForChannels() {
        new BackgroundTask<Void, Void, Set<Program>>() {
            @Override
            protected Set<Program> doInBackground(Void... params) {
                Set<Program> programs = new HashSet<>();
                try {
                    List<Channel> channels = new ArrayList<>(mRecommender.recommendChannels());
                    for (Channel channel : channels) {
                        if (channel.isPhysicalTunerChannel()) {
                            final Program program =
                                    Utils.getCurrentProgram(mContext, channel.getId());
                            if (program != null
                                    && isChannelRecommendationApplicable(channel, program)) {
                                programs.add(program);
                                if (programs.size() >= RECOMMENDATION_COUNT) {
                                    break;
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Can't update preview data", e);
                }
                return programs;
            }

            private boolean isChannelRecommendationApplicable(Channel channel, Program program) {
                final long programDurationMs =
                        program.getEndTimeUtcMillis() - program.getStartTimeUtcMillis();
                if (programDurationMs <= 0) {
                    return false;
                }
                if (TextUtils.isEmpty(program.getPosterArtUri())) {
                    return false;
                }
                if (mParentalControlSettings.isParentalControlsEnabled()
                        && (channel.isLocked()
                                || mParentalControlSettings.isRatingBlocked(
                                        program.getContentRatings()))) {
                    return false;
                }
                long programLeftTimsMs = program.getEndTimeUtcMillis() - System.currentTimeMillis();
                final int programProgress =
                        (programDurationMs <= 0)
                                ? -1
                                : 100 - (int) (programLeftTimsMs * 100 / programDurationMs);

                // We recommend those programs that meet the condition only.
                return programProgress < RECOMMENDATION_THRESHOLD_PROGRESS
                        || programLeftTimsMs > RECOMMENDATION_THRESHOLD_LEFT_TIME_MS;
            }

            @Override
            protected void onPostExecute(Set<Program> programs) {
                updatePreviewDataForChannelsInternal(programs);
            }
        }.execute();
    }

    private void updatePreviewDataForChannelsInternal(Set<Program> programs) {
        long defaultPreviewChannelId =
                mPreviewDataManager.getPreviewChannelId(
                        PreviewDataManager.TYPE_DEFAULT_PREVIEW_CHANNEL);
        if (defaultPreviewChannelId == PreviewDataManager.INVALID_PREVIEW_CHANNEL_ID) {
            // Only create if there is enough programs
            if (programs.size() > MIN_COUNT_TO_ADD_ROW) {
                mPreviewDataManager.createDefaultPreviewChannel(
                        new PreviewDataManager.OnPreviewChannelCreationResultListener() {
                            @Override
                            public void onPreviewChannelCreationResult(
                                    long createdPreviewChannelId) {
                                if (createdPreviewChannelId
                                        != PreviewDataManager.INVALID_PREVIEW_CHANNEL_ID) {
                                    TvContractCompat.requestChannelBrowsable(
                                            mContext, createdPreviewChannelId);
                                    updatePreviewProgramsForPreviewChannel(
                                            createdPreviewChannelId,
                                            generatePreviewProgramContentsFromPrograms(
                                                    createdPreviewChannelId, programs));
                                }
                            }
                        });
            } else if (mJobCompletion != null) {
                if (DEBUG) {
                    Log.d(
                            TAG,
                            "Preview channel not created because there is only "
                                    + programs.size()
                                    + " programs");
                }
                finishJob();
            }
        } else {
            updatePreviewProgramsForPreviewChannel(
                    defaultPreviewChannelId,
                    generatePreviewProgramContentsFromPrograms(defaultPreviewChannelId, programs));
        }
    }

    private Set<PreviewProgramContent> generatePreviewProgramContentsFromPrograms(
            long previewChannelId, Set<Program> programs) {
        Set<PreviewProgramContent> result = new HashSet<>();
        for (Program program : programs) {
            PreviewProgramContent previewProgramContent =
                    PreviewProgramContent.createFromProgram(mContext, previewChannelId, program);
            if (previewProgramContent != null) {
                result.add(previewProgramContent);
            }
        }
        return result;
    }

    private void updatePreviewProgramsForPreviewChannel(
            long previewChannelId, Set<PreviewProgramContent> previewProgramContents) {
        PreviewDataManager.PreviewDataListener previewDataListener =
                new PreviewDataManager.PreviewDataListener() {
                    @Override
                    public void onPreviewDataLoadFinished() {}

                    @Override
                    public void onPreviewDataUpdateFinished() {
                        mPreviewDataManager.removeListener(this);
                        if (DEBUG) Log.d(TAG, "UpdateAsyncTask.onPostExecute");
                        finishJob();
                    }
                };
        mPreviewDataManager.updatePreviewProgramsForChannel(
                previewChannelId, previewProgramContents, previewDataListener);
    }

    /** Job to execute the update of preview programs. */
    /** Periodically updates the preview programs; see {@link #startRoutineService()}. */
    public static class ChannelPreviewUpdateWorker extends ListenableWorker {
        private final Handler mMainHandler = new Handler(Looper.getMainLooper());

        public ChannelPreviewUpdateWorker(
                @NonNull Context context, @NonNull WorkerParameters params) {
            super(context, params);
        }

        /** Called on the main thread. */
        @NonNull
        @Override
        public ListenableFuture<Result> startWork() {
            Starter.start(getApplicationContext());
            ChannelPreviewUpdater updater =
                    ChannelPreviewUpdater.getInstance(getApplicationContext());
            return CallbackToFutureAdapter.getFuture(
                    completer -> {
                        updater.onStartJob(
                                retry ->
                                        completer.set(
                                                retry ? Result.retry() : Result.success()));
                        return "ChannelPreviewUpdateWorker";
                    });
        }

        @Override
        public void onStopped() {
            // May be called on a background thread; the updater is used on the main thread.
            mMainHandler.post(
                    () -> ChannelPreviewUpdater.getInstance(getApplicationContext()).onStopJob());
        }
    }
}
