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

package com.android.tv.common.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import com.android.tv.common.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Helper to display an indeterminate progress dialog using Material 3 styling. */
public final class ProgressDialogHelper {
    private ProgressDialogHelper() {}

    /** Shows a non-cancelable indeterminate Material 3 progress dialog. */
    public static AlertDialog show(
            Context context, @Nullable CharSequence title, @Nullable CharSequence message) {
        return show(context, title, message, false, null);
    }

    /** Shows an indeterminate Material 3 progress dialog. */
    public static AlertDialog show(
            Context context,
            @Nullable CharSequence title,
            @Nullable CharSequence message,
            boolean cancelable,
            @Nullable DialogInterface.OnCancelListener onCancelListener) {
        Context themedContext =
                new ContextThemeWrapper(context, R.style.Theme_TV_Material3DialogContext);
        View contentView =
                LayoutInflater.from(themedContext).inflate(R.layout.tv_progress_dialog, null);
        TextView messageView = contentView.findViewById(R.id.progress_message);
        if (TextUtils.isEmpty(message)) {
            messageView.setVisibility(View.GONE);
        } else {
            messageView.setText(message);
        }
        MaterialAlertDialogBuilder builder =
                new MaterialAlertDialogBuilder(themedContext)
                        .setView(contentView)
                        .setCancelable(cancelable);
        if (!TextUtils.isEmpty(title)) {
            builder.setTitle(title);
        }
        if (onCancelListener != null) {
            builder.setOnCancelListener(onCancelListener);
        }
        return builder.show();
    }
}
