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
package com.android.tv.common.dagger.android;

import android.app.Activity;
import android.app.Application;
import android.app.Service;
import android.content.ContentProvider;
import android.content.Context;

import java.util.Objects;

/** Injects core Android framework types from the {@link HasAndroidInjector} application. */
public final class AndroidInjection {

    /** Injects {@code activity} using its application's {@link AndroidInjector}. */
    public static void inject(Activity activity) {
        Objects.requireNonNull(activity, "activity");
        inject(activity, activity.getApplication());
    }

    /** Injects {@code service} using its application's {@link AndroidInjector}. */
    public static void inject(Service service) {
        Objects.requireNonNull(service, "service");
        inject(service, service.getApplication());
    }

    /**
     * Injects {@code contentProvider} using its application's {@link AndroidInjector}. Content
     * providers are created before {@link Application#onCreate()}, so the application must be able
     * to inject itself lazily from {@link HasAndroidInjector#androidInjector()}.
     */
    public static void inject(ContentProvider contentProvider) {
        Objects.requireNonNull(contentProvider, "contentProvider");
        inject(contentProvider, contentProvider.getContext().getApplicationContext());
    }

    /**
     * Injects {@code target}, which the framework or a library created and which has no
     * dedicated overload (for example a WorkManager worker), using the application of {@code
     * context}.
     */
    public static void inject(Object target, Context context) {
        Objects.requireNonNull(target, "target");
        inject(target, (Object) context.getApplicationContext());
    }

    private static void inject(Object target, Object application) {
        if (!(application instanceof HasAndroidInjector)) {
            throw new RuntimeException(
                    String.format(
                            "%s does not implement %s",
                            application.getClass().getCanonicalName(),
                            HasAndroidInjector.class.getCanonicalName()));
        }
        AndroidInjector<Object> injector = ((HasAndroidInjector) application).androidInjector();
        Objects.requireNonNull(
                injector, application.getClass() + ".androidInjector() returned null");
        injector.inject(target);
    }

    private AndroidInjection() {}
}
