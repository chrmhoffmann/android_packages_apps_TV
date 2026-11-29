/*
 * Copyright (C) 2016 The Android Open Source Project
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

package com.android.tv.dvr.ui.playback;

import android.app.Activity;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaController.TransportControls;
import android.media.session.PlaybackState;
import android.media.tv.TvTrackInfo;
import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.leanback.media.PlaybackBaseControlGlue;
import androidx.leanback.media.PlayerAdapter;
import androidx.leanback.widget.AbstractDetailsDescriptionPresenter;
import androidx.leanback.widget.Action;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.PlaybackControlsRow;
import androidx.leanback.widget.PlaybackControlsRow.ClosedCaptioningAction;
import androidx.leanback.widget.PlaybackControlsRow.FastForwardAction;
import androidx.leanback.widget.PlaybackControlsRow.MultiAction;
import androidx.leanback.widget.PlaybackControlsRow.PlayPauseAction;
import androidx.leanback.widget.PlaybackControlsRow.RewindAction;
import androidx.leanback.widget.PlaybackControlsRowPresenter;
import androidx.leanback.widget.PlaybackRowPresenter;
import androidx.leanback.widget.RowPresenter;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import com.android.tv.R;
import com.android.tv.util.TimeShiftUtils;
import java.util.ArrayList;

/**
 * A helper class to assist {@link DvrPlaybackOverlayFragment} to manage its controls row and send
 * command to the media controller. It also helps to update playback states displayed in the
 * fragment according to information the media session provides.
 */
class DvrPlaybackControlHelper extends PlaybackBaseControlGlue<PlayerAdapter> {
    private static final String TAG = "DvrPlaybackControlHelpr";
    private static final boolean DEBUG = false;

    private static final int AUDIO_ACTION_ID = 1001;
    private static final long INVALID_TIME = -1;

    private int mPlaybackState = PlaybackState.STATE_NONE;
    private int mPlaybackSpeedLevel;
    private long mProgramStartTimeMs = INVALID_TIME;
    private boolean mEnableBuffering = false;
    private boolean mReadyToControl;

    private final DvrPlaybackOverlayFragment mFragment;
    private final MediaController mMediaController;
    private final MediaController.Callback mMediaControllerCallback = new MediaControllerCallback();
    private final int mExtraPaddingTopForNoDescription;
    private final RewindAction mRewindAction;
    private final PlayPauseAction mPlayPauseAction;
    private final FastForwardAction mFastForwardAction;
    private final MultiAction mClosedCaptioningAction;
    private final MultiAction mMultiAudioAction;
    private ArrayObjectAdapter mSecondaryActionsAdapter;
    private PlaybackControlsRow mPlaybackControlsRow;
    @Nullable private View mPlayPauseButton;

    DvrPlaybackControlHelper(Activity activity, DvrPlaybackOverlayFragment overlayFragment) {
        super(
                activity,
                new MediaControllerAdapter(
                        activity.getMediaController(), overlayFragment.getProgramStartTimeMs()));
        mFragment = overlayFragment;
        mMediaController = activity.getMediaController();
        mMediaController.registerCallback(mMediaControllerCallback);
        mExtraPaddingTopForNoDescription =
                activity.getResources()
                        .getDimensionPixelOffset(R.dimen.dvr_playback_controls_extra_padding_top);
        mRewindAction = new RewindAction(activity, TimeShiftUtils.MAX_SPEED_LEVEL);
        mPlayPauseAction = new PlayPauseAction(activity);
        mFastForwardAction = new FastForwardAction(activity, TimeShiftUtils.MAX_SPEED_LEVEL);
        mClosedCaptioningAction = new ClosedCaptioningAction(activity);
        mMultiAudioAction = new MultiAudioAction(activity);
        mProgramStartTimeMs = overlayFragment.getProgramStartTimeMs();
        if (mProgramStartTimeMs != INVALID_TIME) {
            mEnableBuffering = true;
        }
        setPlaybackRowPresenter(onCreateRowPresenter());
    }

    void createControlsRow() {
        mPlaybackControlsRow = new PlaybackControlsRow(this);
        setControlsRow(mPlaybackControlsRow);
        mSecondaryActionsAdapter =
                (ArrayObjectAdapter) mPlaybackControlsRow.getSecondaryActionsAdapter();
    }

    @Override
    protected void onCreatePrimaryActions(ArrayObjectAdapter primaryActionsAdapter) {
        primaryActionsAdapter.add(mRewindAction);
        primaryActionsAdapter.add(mPlayPauseAction);
        primaryActionsAdapter.add(mFastForwardAction);
    }

    @Override
    protected PlaybackRowPresenter onCreateRowPresenter() {
        AbstractDetailsDescriptionPresenter detailsPresenter =
                new AbstractDetailsDescriptionPresenter() {
                    @Override
                    protected void onBindDescription(
                            AbstractDetailsDescriptionPresenter.ViewHolder viewHolder,
                            Object object) {
                        PlaybackBaseControlGlue<?> glue = (PlaybackBaseControlGlue<?>) object;
                        if (glue.isPrepared()) {
                            viewHolder.getTitle().setText(glue.getTitle());
                            viewHolder.getSubtitle().setText(glue.getSubtitle());
                        } else {
                            viewHolder.getTitle().setText("");
                            viewHolder.getSubtitle().setText("");
                        }
                        if (TextUtils.isEmpty(viewHolder.getSubtitle().getText())) {
                            viewHolder.view.setPadding(
                                    viewHolder.view.getPaddingLeft(),
                                    mExtraPaddingTopForNoDescription,
                                    viewHolder.view.getPaddingRight(),
                                    viewHolder.view.getPaddingBottom());
                        }
                    }
                };
        PlaybackControlsRowPresenter presenter =
                new PlaybackControlsRowPresenter(detailsPresenter) {
                    @Override
                    protected void onBindRowViewHolder(RowPresenter.ViewHolder vh, Object item) {
                        super.onBindRowViewHolder(vh, item);
                        vh.setOnKeyListener(DvrPlaybackControlHelper.this);
                        ViewGroup controlBar = (ViewGroup) vh.view.findViewById(R.id.control_bar);
                        mPlayPauseButton = controlBar.getChildAt(1);
                    }

                    @Override
                    protected void onUnbindRowViewHolder(RowPresenter.ViewHolder vh) {
                        super.onUnbindRowViewHolder(vh);
                        vh.setOnKeyListener(null);
                    }
                };
        presenter.setProgressColor(
                getContext().getColor(R.color.play_controls_progress_bar_watched));
        presenter.setBackgroundColor(
                getContext().getColor(R.color.play_controls_body_background_enabled));
        return presenter;
    }

    @Override
    public void onActionClicked(Action action) {
        if (!mReadyToControl) {
            return;
        }
        int trackType;
        if (action.getId() == mClosedCaptioningAction.getId()) {
            trackType = TvTrackInfo.TYPE_SUBTITLE;
        } else if (action.getId() == AUDIO_ACTION_ID) {
            trackType = TvTrackInfo.TYPE_AUDIO;
        } else if (action == mPlayPauseAction) {
            if (mPlaybackState == PlaybackState.STATE_PLAYING) {
                pause();
            } else {
                play();
            }
            return;
        } else if (action == mFastForwardAction) {
            getPlayerAdapter().fastForward();
            return;
        } else if (action == mRewindAction) {
            getPlayerAdapter().rewind();
            return;
        } else {
            return;
        }
        ArrayList<TvTrackInfo> trackInfos = mFragment.getTracks(trackType);
        if (!trackInfos.isEmpty()) {
            showSideFragment(trackInfos, mFragment.getSelectedTrackId(trackType));
        }
    }

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        if (!mReadyToControl) {
            return false;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (mPlaybackState == PlaybackState.STATE_FAST_FORWARDING
                        || mPlaybackState == PlaybackState.STATE_REWINDING) {
                    play();
                    return keyCode == KeyEvent.KEYCODE_BACK
                            || keyCode == KeyEvent.KEYCODE_ESCAPE;
                }
                return false;
            default:
                break;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.isCanceled()) {
            return false;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (mPlaybackState == PlaybackState.STATE_PLAYING) {
                    pause();
                } else {
                    play();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                play();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                pause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                getPlayerAdapter().fastForward();
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                getPlayerAdapter().rewind();
                return true;
            default:
                return false;
        }
    }

    @Override
    public long getSupportedActions() {
        return ACTION_PLAY_PAUSE | ACTION_FAST_FORWARD | ACTION_REWIND;
    }

    /** Unregister media controller's callback. */
    void unregisterCallback() {
        mMediaController.unregisterCallback(mMediaControllerCallback);
    }

    /**
     * Update the secondary controls row.
     *
     * @param hasClosedCaption {@code true} to show the closed caption selection button, {@code
     *     false} to hide it.
     * @param hasMultiAudio {@code true} to show the audio track selection button, {@code false} to
     *     hide it.
     */
    void updateSecondaryRow(boolean hasClosedCaption, boolean hasMultiAudio) {
        if (hasClosedCaption) {
            if (mSecondaryActionsAdapter.indexOf(mClosedCaptioningAction) < 0) {
                mSecondaryActionsAdapter.add(0, mClosedCaptioningAction);
            }
        } else {
            mSecondaryActionsAdapter.remove(mClosedCaptioningAction);
        }
        if (hasMultiAudio) {
            if (mSecondaryActionsAdapter.indexOf(mMultiAudioAction) < 0) {
                mSecondaryActionsAdapter.add(mMultiAudioAction);
            }
        } else {
            mSecondaryActionsAdapter.remove(mMultiAudioAction);
        }
        getHost().notifyPlaybackRowChanged();
    }

    /** Update the focus to play pause button. */
    public void onPlaybackResume() {
        if (mPlayPauseButton != null) {
            mPlayPauseButton.requestFocus();
        }
    }

    @Nullable
    Boolean hasSecondaryRow() {
        if (mSecondaryActionsAdapter == null) {
            return null;
        }
        return mSecondaryActionsAdapter.size() != 0;
    }

    void updateProgress() {
        if (mEnableBuffering && mPlaybackControlsRow != null) {
            super.onUpdateProgress();
            long bufferedTimeMs = System.currentTimeMillis() - mProgramStartTimeMs;
            mPlaybackControlsRow.setBufferedPosition(bufferedTimeMs);
        }
    }

    /** Notifies closed caption being enabled/disabled to update related UI. */
    void onSubtitleTrackStateChanged(boolean enabled) {
        mClosedCaptioningAction.setIndex(
                enabled ? ClosedCaptioningAction.INDEX_ON : ClosedCaptioningAction.INDEX_OFF);
    }

    private void setControlsOverlayAutoHide(boolean enabled) {
        setControlsOverlayAutoHideEnabled(enabled);
        if (getHost() != null) {
            getHost().setControlsOverlayAutoHideEnabled(enabled);
        }
    }

    private void onStateChanged(int state, long positionMs, int speedLevel) {
        if (DEBUG) Log.d(TAG, "onStateChanged");
        getControlsRow().setCurrentPosition(positionMs);
        if (state == mPlaybackState && mPlaybackSpeedLevel == speedLevel) {
            // Only position is changed, no need to update controls row
            return;
        }
        // NOTICE: The below two variables should only be used in this method.
        // The only usage of them is to confirm if the state is changed or not.
        mPlaybackState = state;
        mPlaybackSpeedLevel = speedLevel;
        int ffIndex = 0;
        int rewindIndex = 0;
        switch (state) {
            case PlaybackState.STATE_PLAYING:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PAUSE);
                setControlsOverlayAutoHide(true);
                mReadyToControl = true;
                break;
            case PlaybackState.STATE_PAUSED:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                setControlsOverlayAutoHide(true);
                mReadyToControl = true;
                break;
            case PlaybackState.STATE_FAST_FORWARDING:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                ffIndex = Math.max(0, Math.min(1 + speedLevel, mFastForwardAction.getActionCount() - 1));
                setControlsOverlayAutoHide(false);
                mReadyToControl = true;
                break;
            case PlaybackState.STATE_REWINDING:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                rewindIndex = Math.max(0, Math.min(1 + speedLevel, mRewindAction.getActionCount() - 1));
                setControlsOverlayAutoHide(false);
                mReadyToControl = true;
                break;
            case PlaybackState.STATE_CONNECTING:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                setControlsOverlayAutoHide(false);
                mReadyToControl = false;
                break;
            case PlaybackState.STATE_NONE:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                mReadyToControl = false;
                break;
            default:
                mPlayPauseAction.setIndex(PlayPauseAction.INDEX_PLAY);
                setControlsOverlayAutoHide(true);
                break;
        }
        mFastForwardAction.setIndex(ffIndex);
        mRewindAction.setIndex(rewindIndex);
        ArrayObjectAdapter primaryAdapter =
                (ArrayObjectAdapter) getControlsRow().getPrimaryActionsAdapter();
        if (primaryAdapter != null) {
            primaryAdapter.notifyArrayItemRangeChanged(0, primaryAdapter.size());
        }
        onPlayStateChanged();
    }

    private void showSideFragment(ArrayList<TvTrackInfo> trackInfos, String selectedTrackId) {
        Bundle args = new Bundle();
        args.putParcelableArrayList(DvrPlaybackSideFragment.TRACK_INFOS, trackInfos);
        args.putString(DvrPlaybackSideFragment.SELECTED_TRACK_ID, selectedTrackId);
        DvrPlaybackSideFragment sideFragment = new DvrPlaybackSideFragment();
        sideFragment.setArguments(args);
        mFragment
                .getParentFragmentManager()
                .beginTransaction()
                .hide(mFragment)
                .replace(R.id.dvr_playback_side_fragment, sideFragment)
                .addToBackStack(null)
                .commit();
    }

    private class MediaControllerCallback extends MediaController.Callback {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (DEBUG) Log.d(TAG, "Playback state changed: " + state.getState());
            onStateChanged(state.getState(), state.getPosition(), (int) state.getPlaybackSpeed());
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            String title =
                    metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String subtitle =
                    metadata == null
                            ? ""
                            : metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            setTitle(title != null ? title : "");
            setSubtitle(subtitle != null ? subtitle : "");
        }
    }

    private static class MediaControllerAdapter extends PlayerAdapter {
        private final MediaController mMediaController;
        private final TransportControls mTransportControls;
        private final long mProgramStartTimeMs;
        private final boolean mEnableBuffering;

        MediaControllerAdapter(MediaController mediaController, long programStartTimeMs) {
            mMediaController = mediaController;
            mTransportControls = mediaController.getTransportControls();
            mProgramStartTimeMs = programStartTimeMs;
            mEnableBuffering = programStartTimeMs != INVALID_TIME;
        }

        @Override
        public boolean isPrepared() {
            return mMediaController.getPlaybackState() != null;
        }

        @Override
        public boolean isPlaying() {
            PlaybackState playbackState = mMediaController.getPlaybackState();
            if (playbackState == null) {
                return false;
            }
            int state = playbackState.getState();
            return state != PlaybackState.STATE_NONE
                    && state != PlaybackState.STATE_CONNECTING
                    && state != PlaybackState.STATE_PAUSED;
        }

        @Override
        public void play() {
            mTransportControls.play();
        }

        @Override
        public void pause() {
            mTransportControls.pause();
        }

        @Override
        public void fastForward() {
            mTransportControls.fastForward();
        }

        @Override
        public void rewind() {
            mTransportControls.rewind();
        }

        @Override
        public long getDuration() {
            MediaMetadata mediaMetadata = mMediaController.getMetadata();
            return mediaMetadata == null
                    ? 0
                    : mediaMetadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        }

        @Override
        public long getCurrentPosition() {
            PlaybackState playbackState = mMediaController.getPlaybackState();
            return playbackState == null ? 0 : playbackState.getPosition();
        }

        @Override
        public long getBufferedPosition() {
            return mEnableBuffering ? System.currentTimeMillis() - mProgramStartTimeMs : 0;
        }

        @Override
        public long getSupportedActions() {
            return ACTION_PLAY_PAUSE | ACTION_FAST_FORWARD | ACTION_REWIND;
        }
    }

    private static class MultiAudioAction extends MultiAction {
        MultiAudioAction(Context context) {
            super(AUDIO_ACTION_ID);
            setDrawables(new Drawable[] {context.getDrawable(R.drawable.ic_tvoption_multi_track)});
        }
    }
}
