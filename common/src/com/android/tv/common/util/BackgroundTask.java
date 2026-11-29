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

package com.android.tv.common.util;

import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import androidx.annotation.MainThread;
import androidx.annotation.WorkerThread;
import java.util.ArrayDeque;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Modern replacement for {@code android.os.AsyncTask} backed by {@link ThreadPoolExecutor} and a
 * main-thread {@link Handler}.
 *
 * @param <Params> parameter type passed to {@link #execute}
 * @param <Progress> progress unit type passed to {@link #publishProgress}
 * @param <Result> result type returned by {@link #doInBackground}
 */
public abstract class BackgroundTask<Params, Progress, Result> {
    private static final String TAG = "BackgroundTask";

    private static final int CPU_COUNT = Runtime.getRuntime().availableProcessors();
    private static final int CORE_POOL_SIZE = Math.max(2, Math.min(CPU_COUNT - 1, 4));
    private static final int MAXIMUM_POOL_SIZE = CPU_COUNT * 2 + 1;
    private static final int KEEP_ALIVE_SECONDS = 30;

    private static final ThreadFactory sThreadFactory =
            new ThreadFactory() {
                private final AtomicInteger mCount = new AtomicInteger(1);

                @Override
                public Thread newThread(Runnable r) {
                    return new Thread(r, "BackgroundTask #" + mCount.getAndIncrement());
                }
            };

    public static final Executor THREAD_POOL_EXECUTOR;

    static {
        ThreadPoolExecutor threadPoolExecutor =
                new ThreadPoolExecutor(
                        CORE_POOL_SIZE,
                        MAXIMUM_POOL_SIZE,
                        KEEP_ALIVE_SECONDS,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(),
                        sThreadFactory);
        threadPoolExecutor.allowCoreThreadTimeOut(true);
        THREAD_POOL_EXECUTOR = threadPoolExecutor;
    }

    public static final Executor SERIAL_EXECUTOR = new SerialExecutor();

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    private static class SerialExecutor implements Executor {
        private final ArrayDeque<Runnable> mTasks = new ArrayDeque<>();
        private Runnable mActive;

        @Override
        public synchronized void execute(final Runnable r) {
            mTasks.offer(
                    () -> {
                        try {
                            r.run();
                        } finally {
                            scheduleNext();
                        }
                    });
            if (mActive == null) {
                scheduleNext();
            }
        }

        protected synchronized void scheduleNext() {
            if ((mActive = mTasks.poll()) != null) {
                THREAD_POOL_EXECUTOR.execute(mActive);
            }
        }
    }

    /** Indicates the current status of the task. */
    public enum Status {
        PENDING,
        RUNNING,
        FINISHED,
    }

    private final WorkerRunnable<Params, Result> mWorker;
    private final FutureTask<Result> mFuture;
    private volatile Status mStatus = Status.PENDING;
    private final AtomicBoolean mCancelled = new AtomicBoolean();
    private final AtomicBoolean mTaskInvoked = new AtomicBoolean();

    private abstract static class WorkerRunnable<Params, Result> implements Callable<Result> {
        Params[] mParams;
    }

    /** Creates a new background task. Must be invoked on the UI thread. */
    @MainThread
    public BackgroundTask() {
        mWorker =
                new WorkerRunnable<Params, Result>() {
                    @Override
                    public Result call() throws Exception {
                        mTaskInvoked.set(true);
                        Result result = null;
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                            result = doInBackground(mParams);
                            Binder.flushPendingCommands();
                        } catch (Throwable tr) {
                            mCancelled.set(true);
                            throw tr;
                        } finally {
                            postResult(result);
                        }
                        return result;
                    }
                };

        mFuture =
                new FutureTask<Result>(mWorker) {
                    @Override
                    protected void done() {
                        try {
                            postResultIfNotInvoked(get());
                        } catch (InterruptedException e) {
                            Log.w(TAG, e);
                        } catch (ExecutionException e) {
                            throw new RuntimeException(
                                    "An error occurred while executing doInBackground()",
                                    e.getCause());
                        } catch (CancellationException e) {
                            postResultIfNotInvoked(null);
                        }
                    }
                };
    }

    private void postResultIfNotInvoked(Result result) {
        if (!mTaskInvoked.get()) {
            postResult(result);
        }
    }

    private Result postResult(final Result result) {
        sMainHandler.post(() -> finish(result));
        return result;
    }

    /** Returns the current status of this task. */
    @MainThread
    public final Status getStatus() {
        return mStatus;
    }

    /** Runs on the UI thread before {@link #doInBackground}. */
    @MainThread
    protected void onPreExecute() {}

    /** Performs computation on a background thread. */
    @WorkerThread
    protected abstract Result doInBackground(Params... params);

    /** Runs on the UI thread after {@link #publishProgress} is invoked. */
    @MainThread
    protected void onProgressUpdate(Progress... values) {}

    /** Runs on the UI thread after {@link #doInBackground}. */
    @MainThread
    protected void onPostExecute(Result result) {}

    /** Runs on the UI thread after {@link #cancel(boolean)} if not invoked normally. */
    @MainThread
    protected void onCancelled(Result result) {
        onCancelled();
    }

    /** Runs on the UI thread after {@link #cancel(boolean)}. */
    @MainThread
    protected void onCancelled() {}

    /** Returns {@code true} if this task was cancelled before completing normally. */
    public final boolean isCancelled() {
        return mCancelled.get();
    }

    /** Attempts to cancel execution of this task. */
    public final boolean cancel(boolean mayInterruptIfRunning) {
        mCancelled.set(true);
        return mFuture.cancel(mayInterruptIfRunning);
    }

    /** Waits if necessary for the computation to complete, and then retrieves its result. */
    public final Result get() throws InterruptedException, ExecutionException {
        return mFuture.get();
    }

    /** Waits if necessary for at most the given time for the computation to complete. */
    public final Result get(long timeout, TimeUnit unit)
            throws InterruptedException, ExecutionException, TimeoutException {
        return mFuture.get(timeout, unit);
    }

    /** Executes the task with the specified parameters on {@link #SERIAL_EXECUTOR}. */
    @SafeVarargs
    @MainThread
    public final BackgroundTask<Params, Progress, Result> execute(Params... params) {
        return executeOnExecutor(SERIAL_EXECUTOR, params);
    }

    /** Executes the task with the specified parameters on the given {@link Executor}. */
    @SafeVarargs
    @MainThread
    public final BackgroundTask<Params, Progress, Result> executeOnExecutor(
            Executor exec, Params... params) {
        if (mStatus != Status.PENDING) {
            switch (mStatus) {
                case RUNNING:
                    throw new IllegalStateException(
                            "Cannot execute task: the task is already running.");
                case FINISHED:
                    throw new IllegalStateException(
                            "Cannot execute task: the task has already been executed "
                                    + "(a task can be executed only once)");
                default:
                    break;
            }
        }
        mStatus = Status.RUNNING;
        onPreExecute();
        mWorker.mParams = params;
        exec.execute(mFuture);
        return this;
    }

    /** Convenience version of {@link #execute(Object...)} for a plain {@link Runnable}. */
    public static void execute(Runnable runnable) {
        SERIAL_EXECUTOR.execute(runnable);
    }

    /** Publishes progress updates to the UI thread while {@link #doInBackground} runs. */
    @SafeVarargs
    @WorkerThread
    protected final void publishProgress(final Progress... values) {
        if (!isCancelled()) {
            sMainHandler.post(() -> onProgressUpdate(values));
        }
    }

    private void finish(Result result) {
        if (isCancelled()) {
            onCancelled(result);
        } else {
            onPostExecute(result);
        }
        mStatus = Status.FINISHED;
    }
}
