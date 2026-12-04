/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.tv.tuner.player.buffer;

import android.media.MediaFormat;
import android.util.Log;
import android.util.Pair;
import android.util.SparseIntArray;
import com.android.tv.tuner.data.Track.AtscCaptionTrack;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

/** Manages DVR storage. */
public class DvrStorageManager implements BufferManager.StorageManager {
    private static final String TAG = "DvrStorageManager";

    // TODO: make serializable classes and use protobuf after internal data structure is finalized.
    private static final String KEY_PIXEL_WIDTH_HEIGHT_RATIO =
            "com.google.android.videos.pixelWidthHeightRatio";
    private static final String META_FILE_TYPE_AUDIO = "audio";
    private static final String META_FILE_TYPE_VIDEO = "video";
    private static final String META_FILE_TYPE_CAPTION = "caption";
    private static final String META_FILE_TYPE_SUBTITLE = "subtitle";
    private static final String DVB_SUBTITLING_TYPES_FILE = "subtitle_types";
    /** {@link MediaFormat} key of the Media3 track id of a recorded track. */
    public static final String KEY_TRACK_ID = "track-id";
    private static final String META_FILE_SUFFIX = ".meta";
    private static final String IDX_FILE_SUFFIX = ".idx";
    private static final String IDX_FILE_SUFFIX_V2 = IDX_FILE_SUFFIX + "2";
    private static final int IDX_V2_ENTRY_SIZE = Long.BYTES + Long.BYTES + Integer.BYTES;

    // Size of minimum reserved storage buffer which will be used to save meta files
    // and index files after actual recording finished.
    private static final long MIN_BUFFER_BYTES = 256L * 1024 * 1024;
    private static final int NO_VALUE = -1;
    private static final long NO_VALUE_LONG = -1L;

    private final File mBufferDir;

    // {@code true} when this is for recording, {@code false} when this is for replaying.
    private final boolean mIsRecording;

    public DvrStorageManager(File file, boolean isRecording) {
        mBufferDir = file;
        mBufferDir.mkdirs();
        mIsRecording = isRecording;
    }

    @Override
    public File getBufferDir() {
        return mBufferDir;
    }

    @Override
    public boolean isPersistent() {
        return true;
    }

    @Override
    public boolean reachedStorageMax(long bufferSize, long pendingDelete) {
        return false;
    }

    @Override
    public boolean hasEnoughBuffer(long pendingDelete) {
        return !mIsRecording || mBufferDir.getUsableSpace() >= MIN_BUFFER_BYTES;
    }

    private void readFormatInt(DataInputStream in, MediaFormat mediaFormat, String key)
            throws IOException {
        int val = in.readInt();
        if (val != NO_VALUE) {
            mediaFormat.setInteger(key, val);
        }
    }

    private void readFormatLong(DataInputStream in, MediaFormat mediaFormat, String key)
            throws IOException {
        long val = in.readLong();
        if (val != NO_VALUE_LONG) {
            mediaFormat.setLong(key, val);
        }
    }

    private void readFormatFloat(DataInputStream in, MediaFormat mediaFormat, String key)
            throws IOException {
        float val = in.readFloat();
        if (val != NO_VALUE) {
            mediaFormat.setFloat(key, val);
        }
    }

    private String readString(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len <= 0) {
            return null;
        }
        byte[] strBytes = new byte[len];
        in.readFully(strBytes);
        return new String(strBytes, StandardCharsets.UTF_8);
    }

    private void readFormatString(DataInputStream in, MediaFormat mediaFormat, String key)
            throws IOException {
        String str = readString(in);
        if (str != null) {
            mediaFormat.setString(key, str);
        }
    }

    private void readFormatStringOptional(DataInputStream in, MediaFormat mediaFormat, String key) {
        try {
            String str = readString(in);
            if (str != null) {
                mediaFormat.setString(key, str);
            }
        } catch (IOException e) {
            // Since we are reading optional field, ignore the exception.
        }
    }

    private ByteBuffer readByteBuffer(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len <= 0) {
            return null;
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        ByteBuffer buffer = ByteBuffer.allocate(len);
        buffer.put(bytes);
        buffer.flip();

        return buffer;
    }

    private void readFormatByteBuffer(DataInputStream in, MediaFormat mediaFormat, String key)
            throws IOException {
        ByteBuffer buffer = readByteBuffer(in);
        if (buffer != null) {
            mediaFormat.setByteBuffer(key, buffer);
        }
    }

    @Override
    public List<BufferManager.TrackFormat> readTrackInfoFiles(boolean isAudio) {
        return readTrackInfoFiles(isAudio ? META_FILE_TYPE_AUDIO : META_FILE_TYPE_VIDEO);
    }

    @Override
    public List<BufferManager.TrackFormat> readSubtitleInfoFiles() {
        return readTrackInfoFiles(META_FILE_TYPE_SUBTITLE);
    }

    private List<BufferManager.TrackFormat> readTrackInfoFiles(String type) {
        List<BufferManager.TrackFormat> trackFormatList = new ArrayList<>();
        int index = 0;
        boolean trackNotFound = false;
        do {
            String fileName =
                    type + ((index == 0) ? META_FILE_SUFFIX : (index + META_FILE_SUFFIX));
            File file = new File(getBufferDir(), fileName);
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                String name = readString(in);
                MediaFormat mediaFormat = new MediaFormat();
                readFormatString(in, mediaFormat, MediaFormat.KEY_MIME);
                readFormatInt(in, mediaFormat, MediaFormat.KEY_MAX_INPUT_SIZE);
                readFormatInt(in, mediaFormat, MediaFormat.KEY_WIDTH);
                readFormatInt(in, mediaFormat, MediaFormat.KEY_HEIGHT);
                readFormatInt(in, mediaFormat, MediaFormat.KEY_CHANNEL_COUNT);
                readFormatInt(in, mediaFormat, MediaFormat.KEY_SAMPLE_RATE);
                readFormatFloat(in, mediaFormat, KEY_PIXEL_WIDTH_HEIGHT_RATIO);
                for (int i = 0; i < 3; ++i) {
                    readFormatByteBuffer(in, mediaFormat, "csd-" + i);
                }
                readFormatLong(in, mediaFormat, MediaFormat.KEY_DURATION);

                // This is optional since language field is added later.
                readFormatStringOptional(in, mediaFormat, MediaFormat.KEY_LANGUAGE);
                // So is the track id, added after it.
                readFormatStringOptional(in, mediaFormat, KEY_TRACK_ID);
                trackFormatList.add(new BufferManager.TrackFormat(name, mediaFormat));
            } catch (IOException e) {
                trackNotFound = true;
            }
            index++;
        } while (!trackNotFound);
        return trackFormatList;
    }

    /**
     * Reads caption information from files.
     *
     * @return a list of {@link AtscCaptionTrack} objects which store caption information.
     */
    public List<AtscCaptionTrack> readCaptionInfoFiles() {
        List<AtscCaptionTrack> tracks = new ArrayList<>();
        int index = 0;
        boolean trackNotFound = false;
        do {
            String fileName =
                    META_FILE_TYPE_CAPTION
                            + ((index == 0) ? META_FILE_SUFFIX : (index + META_FILE_SUFFIX));
            File file = new File(getBufferDir(), fileName);
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                byte[] data = new byte[(int) file.length()];
                in.read(data);
                tracks.add(AtscCaptionTrack.parseFrom(data));
            } catch (IOException e) {
                trackNotFound = true;
            }
            index++;
        } while (!trackNotFound);
        return tracks;
    }

    private ArrayList<BufferManager.PositionHolder> readOldIndexFile(File indexFile)
            throws IOException {
        ArrayList<BufferManager.PositionHolder> indices = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new FileInputStream(indexFile))) {
            try {
                long count = in.readLong();
                for (long i = 0; i < count; ++i) {
                    long positionUs = in.readLong();
                    indices.add(new BufferManager.PositionHolder(positionUs, positionUs, 0));
                }
            } catch (EOFException e) {
                // Truncated header or trailing entry from an interrupted or concurrent write;
                // return complete entries.
            }
            return indices;
        }
    }

    private ArrayList<BufferManager.PositionHolder> readNewIndexFile(File indexFile)
            throws IOException {
        ArrayList<BufferManager.PositionHolder> indices = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new FileInputStream(indexFile))) {
            try {
                long count = in.readLong();
                for (long i = 0; i < count; ++i) {
                    long positionUs = in.readLong();
                    long basePositionUs = in.readLong();
                    int offset = in.readInt();
                    indices.add(
                            new BufferManager.PositionHolder(positionUs, basePositionUs, offset));
                }
            } catch (EOFException e) {
                // Truncated header or trailing entry from an interrupted or concurrent write;
                // return complete entries.
            }
            return indices;
        }
    }

    @Override
    public ArrayList<BufferManager.PositionHolder> readIndexFile(String trackId)
            throws IOException {
        File file = new File(getBufferDir(), trackId + IDX_FILE_SUFFIX_V2);
        if (file.exists()) {
            return readNewIndexFile(file);
        } else {
            return readOldIndexFile(new File(getBufferDir(), trackId + IDX_FILE_SUFFIX));
        }
    }

    @Override
    public long getLastIndexedPositionUs(String trackId) throws IOException {
        File file = new File(getBufferDir(), trackId + IDX_FILE_SUFFIX_V2);
        if (file.exists()) {
            try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                long length = in.length();
                if (length < Long.BYTES + IDX_V2_ENTRY_SIZE) {
                    return 0;
                }
                long count = in.readLong();
                long completeEntries = Math.min(count, (length - Long.BYTES) / IDX_V2_ENTRY_SIZE);
                if (completeEntries <= 0) {
                    return 0;
                }
                in.seek(Long.BYTES + (completeEntries - 1) * IDX_V2_ENTRY_SIZE);
                return in.readLong();
            }
        }
        File oldFile = new File(getBufferDir(), trackId + IDX_FILE_SUFFIX);
        if (!oldFile.exists()) {
            return 0;
        }
        ArrayList<BufferManager.PositionHolder> keyPositions = readOldIndexFile(oldFile);
        return keyPositions.isEmpty() ? 0 : keyPositions.get(keyPositions.size() - 1).positionUs;
    }

    private void writeFormatInt(DataOutputStream out, MediaFormat mediaFormat, String key)
            throws IOException {
        if (mediaFormat.containsKey(key)) {
            out.writeInt(mediaFormat.getInteger(key));
        } else {
            out.writeInt(NO_VALUE);
        }
    }

    private void writeFormatLong(DataOutputStream out, MediaFormat mediaFormat, String key)
            throws IOException {
        if (mediaFormat.containsKey(key)) {
            out.writeLong(mediaFormat.getLong(key));
        } else {
            out.writeLong(NO_VALUE_LONG);
        }
    }

    private void writeFormatFloat(DataOutputStream out, MediaFormat mediaFormat, String key)
            throws IOException {
        if (mediaFormat.containsKey(key)) {
            out.writeFloat(mediaFormat.getFloat(key));
        } else {
            out.writeFloat(NO_VALUE);
        }
    }

    private void writeString(DataOutputStream out, String str) throws IOException {
        byte[] data = str.getBytes(StandardCharsets.UTF_8);
        out.writeInt(data.length);
        if (data.length > 0) {
            out.write(data);
        }
    }

    private void writeFormatString(DataOutputStream out, MediaFormat mediaFormat, String key)
            throws IOException {
        if (mediaFormat.containsKey(key)) {
            writeString(out, mediaFormat.getString(key));
        } else {
            out.writeInt(0);
        }
    }

    private void writeByteBuffer(DataOutputStream out, ByteBuffer buffer) throws IOException {
        byte[] data = new byte[buffer.limit()];
        buffer.get(data);
        buffer.flip();
        out.writeInt(data.length);
        if (data.length > 0) {
            out.write(data);
        } else {
            out.writeInt(0);
        }
    }

    private void writeFormatByteBuffer(DataOutputStream out, MediaFormat mediaFormat, String key)
            throws IOException {
        if (mediaFormat.containsKey(key)) {
            writeByteBuffer(out, mediaFormat.getByteBuffer(key));
        } else {
            out.writeInt(0);
        }
    }

    @Override
    public void writeTrackInfoFiles(List<BufferManager.TrackFormat> formatList, boolean isAudio)
            throws IOException {
        writeTrackInfoFiles(formatList, isAudio ? META_FILE_TYPE_AUDIO : META_FILE_TYPE_VIDEO);
    }

    @Override
    public void writeSubtitleInfoFiles(List<BufferManager.TrackFormat> formatList)
            throws IOException {
        writeTrackInfoFiles(formatList, META_FILE_TYPE_SUBTITLE);
    }

    private void writeTrackInfoFiles(List<BufferManager.TrackFormat> formatList, String type)
            throws IOException {
        for (int i = 0; i < formatList.size(); ++i) {
            BufferManager.TrackFormat trackFormat = formatList.get(i);
            String fileName =
                    type + ((i == 0) ? META_FILE_SUFFIX : (i + META_FILE_SUFFIX));
            File file = new File(getBufferDir(), fileName);
            // Write a new file and rename it over the old one, so that being killed halfway
            // leaves the old meta file instead of a cut-off one that can't be played.
            File tempFile = new File(getBufferDir(), fileName + ".tmp");
            boolean renamed = false;
            try {
                try (FileOutputStream fos = new FileOutputStream(tempFile);
                        DataOutputStream out = new DataOutputStream(fos)) {
                    writeString(out, trackFormat.trackId);
                    writeFormatString(out, trackFormat.mediaFormat, MediaFormat.KEY_MIME);
                    writeFormatInt(out, trackFormat.mediaFormat, MediaFormat.KEY_MAX_INPUT_SIZE);
                    writeFormatInt(out, trackFormat.mediaFormat, MediaFormat.KEY_WIDTH);
                    writeFormatInt(out, trackFormat.mediaFormat, MediaFormat.KEY_HEIGHT);
                    writeFormatInt(out, trackFormat.mediaFormat, MediaFormat.KEY_CHANNEL_COUNT);
                    writeFormatInt(out, trackFormat.mediaFormat, MediaFormat.KEY_SAMPLE_RATE);
                    writeFormatFloat(out, trackFormat.mediaFormat, KEY_PIXEL_WIDTH_HEIGHT_RATIO);
                    for (int j = 0; j < 3; ++j) {
                        writeFormatByteBuffer(out, trackFormat.mediaFormat, "csd-" + j);
                    }
                    writeFormatLong(out, trackFormat.mediaFormat, MediaFormat.KEY_DURATION);
                    writeFormatString(out, trackFormat.mediaFormat, MediaFormat.KEY_LANGUAGE);
                    writeFormatString(out, trackFormat.mediaFormat, KEY_TRACK_ID);
                    out.flush();
                    fos.getFD().sync();
                }
                if (!tempFile.renameTo(file)) {
                    throw new IOException("Unable to rename " + tempFile + " to " + file);
                }
                renamed = true;
            } finally {
                if (!renamed) {
                    tempFile.delete();
                }
            }
        }
    }

    /**
     * Writes the subtitling_type (EN 300 468) of the recording's DVB subtitle services, keyed by
     * the Media3 track id number of their tracks.
     */
    public void writeDvbSubtitlingTypes(SparseIntArray subtitlingTypes) {
        File file = new File(getBufferDir(), DVB_SUBTITLING_TYPES_FILE);
        File tempFile = new File(getBufferDir(), DVB_SUBTITLING_TYPES_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tempFile);
                DataOutputStream out = new DataOutputStream(fos)) {
            out.writeInt(subtitlingTypes.size());
            for (int i = 0; i < subtitlingTypes.size(); i++) {
                out.writeInt(subtitlingTypes.keyAt(i));
                out.writeInt(subtitlingTypes.valueAt(i));
            }
            out.flush();
            fos.getFD().sync();
        } catch (IOException e) {
            Log.w(TAG, "Failed to write the subtitling types", e);
            tempFile.delete();
            return;
        }
        if (!tempFile.renameTo(file)) {
            tempFile.delete();
        }
    }

    /** Reads what {@link #writeDvbSubtitlingTypes} wrote, or nothing if it didn't. */
    public SparseIntArray readDvbSubtitlingTypes() {
        SparseIntArray subtitlingTypes = new SparseIntArray();
        File file = new File(getBufferDir(), DVB_SUBTITLING_TYPES_FILE);
        if (!file.exists()) {
            return subtitlingTypes;
        }
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int key = in.readInt();
                subtitlingTypes.put(key, in.readInt());
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to read the subtitling types", e);
        }
        return subtitlingTypes;
    }

    /**
     * Writes caption information to files.
     *
     * @param tracks a list of {@link AtscCaptionTrack} objects which store caption information.
     */
    public void writeCaptionInfoFiles(List<AtscCaptionTrack> tracks) {
        if (tracks == null || tracks.isEmpty()) {
            return;
        }
        for (int i = 0; i < tracks.size(); i++) {
            AtscCaptionTrack track = tracks.get(i);
            String fileName =
                    META_FILE_TYPE_CAPTION + ((i == 0) ? META_FILE_SUFFIX : (i + META_FILE_SUFFIX));
            File file = new File(getBufferDir(), fileName);
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
                track.writeTo(out);
            } catch (Exception e) {
                Log.e(TAG, "Fail to write caption info to files", e);
            }
        }
    }

    @Override
    public void writeIndexFile(String trackName, SortedMap<Long, Pair<SampleChunk, Integer>> index)
            throws IOException {
        File indexFile = new File(getBufferDir(), trackName + IDX_FILE_SUFFIX_V2);
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(indexFile))) {
            out.writeLong(index.size());
            for (Map.Entry<Long, Pair<SampleChunk, Integer>> entry : index.entrySet()) {
                out.writeLong(entry.getKey());
                out.writeLong(entry.getValue().first.getStartPositionUs());
                out.writeInt(entry.getValue().second);
            }
        }
    }

    @Override
    public void updateIndexFile(
            String trackName, int size, long position, SampleChunk sampleChunk, int offset)
            throws IOException {
        File indexFile = new File(getBufferDir(), trackName + IDX_FILE_SUFFIX_V2);
        if (!indexFile.exists()) {
            indexFile.createNewFile();
        }
        RandomAccessFile accessFile = new RandomAccessFile(indexFile, "rw");
        accessFile.seek(0);
        accessFile.writeLong(size);
        accessFile.seek(accessFile.length());
        accessFile.writeLong(position);
        accessFile.writeLong(sampleChunk.getStartPositionUs());
        accessFile.writeInt(offset);
        accessFile.close();
    }
}
