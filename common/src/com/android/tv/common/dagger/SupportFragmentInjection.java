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

package com.android.tv.common.dagger;

import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import com.android.tv.common.dagger.android.AndroidInjector;
import com.android.tv.common.dagger.android.HasAndroidInjector;
import dagger.internal.Preconditions;

/** Injects dependencies into AndroidX {@link Fragment} instances using Dagger's {@link HasAndroidInjector}. */
public final class SupportFragmentInjection {
    private SupportFragmentInjection() {}

    /** Injects {@code fragment} using the nearest ancestor or application {@link HasAndroidInjector}. */
    public static void inject(Fragment fragment) {
        Preconditions.checkNotNull(fragment, "fragment");
        HasAndroidInjector hasAndroidInjector = findHasAndroidInjector(fragment);
        AndroidInjector<Object> androidInjector = hasAndroidInjector.androidInjector();
        Preconditions.checkNotNull(
                androidInjector,
                "%s.androidInjector() returned null",
                hasAndroidInjector.getClass());
        androidInjector.inject(fragment);
    }

    private static HasAndroidInjector findHasAndroidInjector(Fragment fragment) {
        Fragment parentFragment = fragment;
        while ((parentFragment = parentFragment.getParentFragment()) != null) {
            if (parentFragment instanceof HasAndroidInjector) {
                return (HasAndroidInjector) parentFragment;
            }
        }
        FragmentActivity activity = fragment.getActivity();
        if (activity instanceof HasAndroidInjector) {
            return (HasAndroidInjector) activity;
        }
        if (activity != null && activity.getApplication() instanceof HasAndroidInjector) {
            return (HasAndroidInjector) activity.getApplication();
        }
        throw new IllegalArgumentException(
                String.format("No injector was found for %s", fragment.getClass().getCanonicalName()));
    }
}
