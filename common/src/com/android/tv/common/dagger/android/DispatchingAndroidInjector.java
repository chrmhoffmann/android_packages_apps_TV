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

import java.util.Map;

import javax.inject.Inject;
import javax.inject.Provider;

/**
 * Injects members of an object by looking up its exact runtime class in the map bound through
 * {@link AndroidInjectionModule}.
 */
public final class DispatchingAndroidInjector<T> implements AndroidInjector<T> {
    private final Map<Class<?>, Provider<AndroidInjector<Object>>> mInjectors;

    @Inject
    DispatchingAndroidInjector(Map<Class<?>, Provider<AndroidInjector<Object>>> injectors) {
        mInjectors = injectors;
    }

    /**
     * Injects {@code instance} if an injector is bound for its class.
     *
     * @return {@code true} if an injector was found
     */
    public boolean maybeInject(T instance) {
        Provider<AndroidInjector<Object>> provider = mInjectors.get(instance.getClass());
        if (provider == null) {
            return false;
        }
        provider.get().inject(instance);
        return true;
    }

    @Override
    public void inject(T instance) {
        if (!maybeInject(instance)) {
            throw new IllegalArgumentException(
                    "No injector bound for "
                            + instance.getClass().getCanonicalName()
                            + ". Add an @IntoMap @ClassKey AndroidInjector<Object> binding for it.");
        }
    }
}
