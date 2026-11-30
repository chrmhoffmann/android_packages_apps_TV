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

import dagger.MembersInjector;

/**
 * Performs members-injection for a concrete type.
 *
 * <p>Minimal in-tree replacement for {@code dagger.android.AndroidInjector}, which is not available
 * in AOSP. Application components extend {@code AndroidInjector<MyApplication>} so Dagger generates
 * {@code inject(MyApplication)}.
 */
public interface AndroidInjector<T> {

    /** Injects the members of {@code instance}. */
    void inject(T instance);

    /**
     * Adapts a Dagger {@link MembersInjector} for use as a value in the class-keyed injector map
     * declared by {@link AndroidInjectionModule}.
     *
     * <pre>{@code
     * @Provides
     * @IntoMap
     * @ClassKey(MyActivity.class)
     * static AndroidInjector<Object> myActivityInjector(MembersInjector<MyActivity> injector) {
     *     return AndroidInjector.of(injector);
     * }
     * }</pre>
     */
    @SuppressWarnings("unchecked")
    static AndroidInjector<Object> of(MembersInjector<?> membersInjector) {
        MembersInjector<Object> injector = (MembersInjector<Object>) membersInjector;
        return injector::injectMembers;
    }
}
