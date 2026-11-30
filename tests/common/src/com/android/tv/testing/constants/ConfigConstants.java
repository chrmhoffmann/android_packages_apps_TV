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

package com.android.tv.testing.constants;

import android.os.Build;

/** Constants for Robolectic Config. */
public final class ConfigConstants {

    public static final String MANIFEST = "vendor/unbundled_google/packages/TV/AndroidManifest.xml";
    /**
     * SDK the Robolectric tests run on: the newest prebuilt Robolectric runtime (Android 16).
     *
     * <p>Note: LiveTv currently declares minSdk 37, so Robolectric refuses to load the test APKs on
     * this runtime. The in-tree {@code android-all-current} runtime would match, but on LineageOS it
     * fails to load {@code org.lineageos.platform-res.apk} into the system AssetManager. Lowering
     * LiveTv's minSdk to 36 makes the tests runnable.
     */
    public static final int SDK = Build.VERSION_CODES.BAKLAVA;

    private ConfigConstants() {}
}
