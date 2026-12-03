/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.tv.ui.sidepanel;

import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.leanback.widget.VerticalGridView;
import com.android.tv.R;
import com.android.tv.data.ChannelImpl;
import com.android.tv.data.api.Channel;
import com.android.tv.util.Utils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Lets the user move channels up and down. Channels are numbered by their position within their
 * input, starting from 1.
 */
public class ChannelReorderFragment extends SideFragment<Item> {
    private static final String TRACKER_LABEL = "reorder channels";

    private final List<Item> mItems = new ArrayList<>();
    private ReorderItem mHeldItem;
    private boolean mOrderChanged;

    @Override
    protected String getTitle() {
        return getString(R.string.side_panel_title_reorder_channels);
    }

    @Override
    public String getTrackerLabel() {
        return TRACKER_LABEL;
    }

    @Override
    protected List<Item> getItemList() {
        mItems.clear();
        mHeldItem = null;
        mItems.add(new DividerItem(getString(R.string.reorder_channels_hint)));
        List<Channel> channels = getChannelDataManager().getChannelList();
        Collections.sort(
                channels,
                new ChannelImpl.DefaultComparator(
                        getActivity(), getMainActivity().getTvInputManagerHelper()));
        String inputId = null;
        for (Channel channel : channels) {
            if (!Objects.equals(channel.getInputId(), inputId)) {
                inputId = channel.getInputId();
                mItems.add(
                        new DividerItem(
                                Utils.loadLabel(
                                        getActivity(),
                                        getMainActivity()
                                                .getTvInputManagerHelper()
                                                .getTvInputInfo(inputId))));
            }
            mItems.add(new ReorderItem(channel));
        }
        return mItems;
    }

    @Override
    public View onCreateView(
            LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = super.onCreateView(inflater, container, savedInstanceState);
        VerticalGridView listView = view.findViewById(R.id.side_panel_list);
        listView.setOnKeyInterceptListener(
                event -> {
                    if (mHeldItem == null) {
                        return false;
                    }
                    int keyCode = event.getKeyCode();
                    if (keyCode != KeyEvent.KEYCODE_DPAD_UP
                            && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
                        return false;
                    }
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        moveHeldItem(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                    }
                    // Keep the focus on the held channel.
                    return true;
                });
        int firstChannel = 0;
        long currentChannelId = getMainActivity().getCurrentChannelId();
        for (int i = 0; i < mItems.size(); i++) {
            if (mItems.get(i) instanceof ReorderItem) {
                long id = ((ReorderItem) mItems.get(i)).mChannel.getId();
                if (firstChannel == 0 || id == currentChannelId) {
                    firstChannel = i;
                }
                if (id == currentChannelId) {
                    break;
                }
            }
        }
        setSelectedPosition(firstChannel);
        return view;
    }

    @Override
    public void onDestroyView() {
        saveOrder();
        mHeldItem = null;
        super.onDestroyView();
    }

    private void moveHeldItem(int direction) {
        int from = mItems.indexOf(mHeldItem);
        int to = from + direction;
        // Channels only move within their input.
        if (to < 0 || to >= mItems.size() || !(mItems.get(to) instanceof ReorderItem)) {
            return;
        }
        Item other = mItems.get(to);
        Collections.swap(mItems, from, to);
        mOrderChanged = true;
        notifyItemMoved(from, to);
        // Both rows keep their views; only their numbers change.
        mHeldItem.notifyUpdated();
        other.notifyUpdated();
        setSelectedPosition(to);
    }

    /** Returns the 1-based position of the channel within its input. */
    private int getNumber(ReorderItem item) {
        int number = 0;
        for (int i = mItems.indexOf(item); i >= 0 && mItems.get(i) instanceof ReorderItem; i--) {
            number++;
        }
        return number;
    }

    private void saveOrder() {
        if (!mOrderChanged) {
            return;
        }
        mOrderChanged = false;
        Map<Long, String> numbers = new HashMap<>();
        for (Item item : mItems) {
            if (item instanceof ReorderItem) {
                ReorderItem reorderItem = (ReorderItem) item;
                String number = String.valueOf(getNumber(reorderItem));
                if (!number.equals(reorderItem.mChannel.getDisplayNumber())) {
                    numbers.put(reorderItem.mChannel.getId(), number);
                }
            }
        }
        getChannelDataManager().updateDisplayNumbers(numbers);
    }

    private class ReorderItem extends Item {
        private final Channel mChannel;
        private View mIcon;
        private TextView mNumberView;
        private TextView mNameView;
        private TextView mProgramView;

        ReorderItem(Channel channel) {
            mChannel = channel;
        }

        @Override
        protected int getResourceId() {
            return R.layout.option_item_channel_reorder;
        }

        @Override
        protected void onBind(View view) {
            super.onBind(view);
            mIcon = view.findViewById(R.id.reorder_icon);
            mNumberView = view.findViewById(R.id.channel_number);
            mNameView = view.findViewById(R.id.channel_name);
            mProgramView = view.findViewById(R.id.program_title);
        }

        @Override
        protected void onUnbind() {
            mIcon = null;
            mNumberView = null;
            mNameView = null;
            mProgramView = null;
            super.onUnbind();
        }

        @Override
        protected void onUpdate() {
            super.onUpdate();
            mIcon.setVisibility(mHeldItem == this ? View.VISIBLE : View.INVISIBLE);
            mNumberView.setText(String.valueOf(getNumber(this)));
            mNameView.setText(mChannel.getDisplayName());
            mProgramView.setText(null);
        }

        @Override
        protected void onSelected() {
            if (mHeldItem == this) {
                mHeldItem = null;
                saveOrder();
            } else {
                ReorderItem previous = mHeldItem;
                mHeldItem = this;
                if (previous != null) {
                    previous.notifyUpdated();
                }
            }
            notifyUpdated();
        }
    }
}
