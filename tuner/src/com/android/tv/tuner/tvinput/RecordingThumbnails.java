/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.tv.tuner.tvinput;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.tv.TvContract.RecordedPrograms;
import android.net.Uri;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.android.tv.tuner.player.buffer.BufferManager;
import com.android.tv.tuner.player.buffer.DvrStorageManager;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Makes a still picture of each recording for its tile in the recordings list, since the program
 * guide gives none.
 *
 * <p>The picture is a video key frame from a little into the recording, saved as {@value
 * #THUMBNAIL_FILE_NAME} in the recording's directory (so it goes when the recording is deleted)
 * and served to Live TV by {@link RecordingThumbnailProvider}.
 */
public final class RecordingThumbnails {
    private static final String TAG = "RecordingThumbnails";

    static final String THUMBNAIL_FILE_NAME = "thumbnail.jpg";
    private static final String AUTHORITY_SUFFIX = ".recordingthumbnails";
    /** How TunerRecordingSessionWorker names recording directories. */
    static final Pattern RECORDING_DIR_NAME = Pattern.compile("[0-9a-f]{16}_[0-9a-f]{16}");

    /** Where to take the picture: this far in, or halfway through a shorter recording. */
    private static final long FRAME_POSITION_US = 30_000_000;
    /** Samples after the key frame to hand to the decoder too, e.g. for the second field. */
    private static final int MAX_SAMPLES = 8;
    private static final int THUMBNAIL_WIDTH = 1280;
    private static final long DECODE_TIMEOUT_MS = 5000;
    private static final long CODEC_WAIT_US = 10_000;
    private static final int JPEG_QUALITY = 92;

    private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

    private RecordingThumbnails() {}

    /** Returns the authority of {@link RecordingThumbnailProvider} in this package. */
    static String getAuthority(Context context) {
        return context.getPackageName() + AUTHORITY_SUFFIX;
    }

    /** Runs {@link #ensure} on a background thread. */
    static void ensureInBackground(Context context, File recordingDir) {
        Context appContext = context.getApplicationContext();
        sExecutor.execute(() -> ensure(appContext, recordingDir));
    }

    /**
     * Gives the recording's program a picture of the recording, unless it already has one. The
     * recording must not be running anymore.
     */
    @WorkerThread
    static void ensure(Context context, File recordingDir) {
        String authority = getAuthority(context);
        if (context.getPackageManager().resolveContentProvider(authority, 0) == null) {
            return;
        }
        try {
            ContentResolver resolver = context.getContentResolver();
            String selection = RecordedPrograms.COLUMN_RECORDING_DATA_URI + "=?";
            String[] selectionArgs = {Uri.fromFile(recordingDir).toString()};
            try (Cursor c =
                    resolver.query(
                            RecordedPrograms.CONTENT_URI,
                            new String[] {RecordedPrograms.COLUMN_THUMBNAIL_URI},
                            selection,
                            selectionArgs,
                            null)) {
                if (c == null || !c.moveToFirst() || !TextUtils.isEmpty(c.getString(0))) {
                    // Deleted, or the program guide gave it a picture.
                    return;
                }
            }
            File thumbnail = new File(recordingDir, THUMBNAIL_FILE_NAME);
            if (!thumbnail.exists() && !createThumbnail(recordingDir, thumbnail)) {
                return;
            }
            Uri uri =
                    new Uri.Builder()
                            .scheme(ContentResolver.SCHEME_CONTENT)
                            .authority(authority)
                            .appendPath(recordingDir.getName())
                            .build();
            ContentValues values = new ContentValues();
            values.put(RecordedPrograms.COLUMN_THUMBNAIL_URI, uri.toString());
            resolver.update(RecordedPrograms.CONTENT_URI, values, selection, selectionArgs);
            Log.i(TAG, "Made a picture of " + recordingDir.getName());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to make a picture of " + recordingDir, e);
        }
    }

    /** Writes a picture of the recording to {@code thumbnail}. */
    private static boolean createThumbnail(File recordingDir, File thumbnail) throws IOException {
        DvrStorageManager storage = new DvrStorageManager(recordingDir, false);
        List<BufferManager.TrackFormat> videos = storage.readTrackInfoFiles(false);
        if (videos.isEmpty()) {
            return false;
        }
        BufferManager.TrackFormat video = videos.get(0);
        List<BufferManager.PositionHolder> keyFrames = storage.readIndexFile(video.trackId);
        if (keyFrames.isEmpty()) {
            return false;
        }
        long targetUs =
                Math.min(FRAME_POSITION_US, keyFrames.get(keyFrames.size() - 1).positionUs / 2);
        BufferManager.PositionHolder keyFrame = keyFrames.get(keyFrames.size() - 1);
        for (BufferManager.PositionHolder position : keyFrames) {
            if (position.positionUs >= targetUs) {
                keyFrame = position;
                break;
            }
        }

        List<Sample> samples = readSamples(recordingDir, video.trackId, keyFrame);
        Bitmap frame = samples.isEmpty() ? null : decodeFrame(video.mediaFormat, samples);
        if (frame == null) {
            Log.w(TAG, "No frame decoded from " + recordingDir);
            return false;
        }
        File tempThumbnail = new File(recordingDir, THUMBNAIL_FILE_NAME + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tempThumbnail)) {
                if (!frame.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    return false;
                }
            }
            return tempThumbnail.renameTo(thumbnail);
        } finally {
            frame.recycle();
            tempThumbnail.delete();
        }
    }

    private static final class Sample {
        final long timeUs;
        final byte[] data;

        Sample(long timeUs, byte[] data) {
            this.timeUs = timeUs;
            this.data = data;
        }
    }

    /** Reads the key frame and up to {@link #MAX_SAMPLES} samples in all from its chunk file. */
    private static List<Sample> readSamples(
            File recordingDir, String trackId, BufferManager.PositionHolder keyFrame)
            throws IOException {
        // Named like BufferManager names chunk files.
        File chunk =
                new File(
                        recordingDir,
                        String.format(
                                Locale.ENGLISH, "%s_%016x.chunk", trackId, keyFrame.basePositionUs));
        List<Sample> samples = new ArrayList<>(MAX_SAMPLES);
        try (RandomAccessFile in = new RandomAccessFile(chunk, "r")) {
            in.seek(keyFrame.offset);
            while (samples.size() < MAX_SAMPLES) {
                // Sample layout written by SampleChunk: size, flags, time, data.
                int size = in.readInt();
                in.readInt();
                long timeUs = in.readLong();
                long remaining = in.length() - in.getFilePointer();
                if (size <= 0 || size > remaining) {
                    break;
                }
                byte[] data = new byte[size];
                in.readFully(data);
                samples.add(new Sample(timeUs, data));
            }
        } catch (EOFException e) {
            // The chunk ends here: decode what there is.
        }
        return samples;
    }

    /**
     * Decodes the first frame of {@code samples}. Uses a software decoder with output to memory,
     * converting the picture itself: frames that go through the composer's buffers can come out
     * with the wrong colors.
     */
    @Nullable
    private static Bitmap decodeFrame(MediaFormat videoFormat, List<Sample> samples)
            throws IOException {
        String mime = videoFormat.getString(MediaFormat.KEY_MIME);
        if (mime == null
                || !videoFormat.containsKey(MediaFormat.KEY_WIDTH)
                || !videoFormat.containsKey(MediaFormat.KEY_HEIGHT)) {
            return null;
        }
        int width = videoFormat.getInteger(MediaFormat.KEY_WIDTH);
        int height = videoFormat.getInteger(MediaFormat.KEY_HEIGHT);
        if (width <= 0 || height <= 0) {
            return null;
        }
        MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
        for (int i = 0; i < 3; ++i) {
            String key = "csd-" + i;
            if (videoFormat.containsKey(key)) {
                format.setByteBuffer(key, videoFormat.getByteBuffer(key));
            }
        }
        int maxSampleSize =
                videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)
                        ? videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        : 0;
        for (Sample sample : samples) {
            maxSampleSize = Math.max(maxSampleSize, sample.data.length);
        }
        if (maxSampleSize > 0) {
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxSampleSize);
        }
        format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        String decoderName = findSoftwareDecoder(mime);
        MediaCodec codec =
                decoderName != null
                        ? MediaCodec.createByCodecName(decoderName)
                        : MediaCodec.createDecoderByType(mime);
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            int next = 0;
            boolean inputEnded = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadlineMs = SystemClock.elapsedRealtime() + DECODE_TIMEOUT_MS;
            while (SystemClock.elapsedRealtime() < deadlineMs) {
                if (!inputEnded) {
                    int inputIndex = codec.dequeueInputBuffer(CODEC_WAIT_US);
                    if (inputIndex >= 0) {
                        if (next < samples.size()) {
                            Sample sample = samples.get(next++);
                            ByteBuffer input = codec.getInputBuffer(inputIndex);
                            if (input == null || sample.data.length > input.capacity()) {
                                Log.w(
                                        TAG,
                                        "Input buffer too small for sample ("
                                                + sample.data.length
                                                + " bytes)");
                                return null;
                            }
                            input.clear();
                            input.put(sample.data);
                            codec.queueInputBuffer(
                                    inputIndex, 0, sample.data.length, sample.timeUs, 0);
                        } else {
                            codec.queueInputBuffer(
                                    inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        }
                    }
                }
                int outputIndex = codec.dequeueOutputBuffer(info, CODEC_WAIT_US);
                if (outputIndex >= 0) {
                    if (info.size > 0) {
                        try (Image image = codec.getOutputImage(outputIndex)) {
                            if (image != null) {
                                return toBitmap(image, videoFormat);
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false);
                        }
                    } else {
                        codec.releaseOutputBuffer(outputIndex, false);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        return null;
                    }
                }
            }
            return null;
        } finally {
            codec.release();
        }
    }

    @Nullable
    private static String findSoftwareDecoder(String mime) {
        for (MediaCodecInfo info :
                new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || !info.isSoftwareOnly()) {
                continue;
            }
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) {
                    return info.getName();
                }
            }
        }
        return null;
    }

    /**
     * Converts a YUV 4:2:0 picture to RGB at full resolution, then scales it with filtering to the
     * display aspect ratio and at most {@link #THUMBNAIL_WIDTH} wide. The picture is also the
     * background of the recording's details screen, so it needs the detail.
     */
    @Nullable
    private static Bitmap toBitmap(Image image, MediaFormat videoFormat) {
        int byteOffset;
        switch (image.getFormat()) {
            case ImageFormat.YUV_420_888:
                byteOffset = 0;
                break;
            case ImageFormat.YCBCR_P010:
                byteOffset = 1;
                break;
            default:
                return null;
        }
        Rect crop = image.getCropRect();
        Image.Plane[] planes = image.getPlanes();
        int cropWidth = crop.width();
        int cropHeight = crop.height();
        if (planes.length < 3 || cropWidth <= 0 || cropHeight <= 0) {
            return null;
        }
        // The meta width already has the pixel aspect ratio applied.
        int displayWidth =
                videoFormat.containsKey(MediaFormat.KEY_WIDTH)
                        ? videoFormat.getInteger(MediaFormat.KEY_WIDTH)
                        : cropWidth;
        int displayHeight =
                videoFormat.containsKey(MediaFormat.KEY_HEIGHT)
                        ? videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
                        : cropHeight;
        if (displayWidth <= 0 || displayHeight <= 0) {
            displayWidth = cropWidth;
            displayHeight = cropHeight;
        }
        int width = Math.min(THUMBNAIL_WIDTH, displayWidth);
        int height = Math.max(1, Math.round((float) width * displayHeight / displayWidth));

        byte[] yData = toArray(planes[0].getBuffer());
        byte[] uData = toArray(planes[1].getBuffer());
        byte[] vData = toArray(planes[2].getBuffer());
        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();
        // BT.709 for HD, BT.601 for SD, limited range.
        boolean hd = cropHeight >= 720;
        float rv = hd ? 1.793f : 1.596f;
        float gu = hd ? 0.213f : 0.391f;
        float gv = hd ? 0.533f : 0.813f;
        float bu = hd ? 2.112f : 2.018f;

        int[] pixels = new int[cropWidth * cropHeight];
        for (int y = 0; y < cropHeight; ++y) {
            int srcY = crop.top + y;
            int yRow = srcY * yRowStride;
            int uRow = (srcY / 2) * uRowStride;
            int vRow = (srcY / 2) * vRowStride;
            for (int x = 0; x < cropWidth; ++x) {
                int srcX = crop.left + x;
                float luma =
                        1.164f
                                * ((yData[yRow + srcX * yPixelStride + byteOffset] & 0xff) - 16);
                int u = (uData[uRow + (srcX / 2) * uPixelStride + byteOffset] & 0xff) - 128;
                int v = (vData[vRow + (srcX / 2) * vPixelStride + byteOffset] & 0xff) - 128;
                int r = clamp(luma + rv * v);
                int g = clamp(luma - gu * u - gv * v);
                int b = clamp(luma + bu * u);
                pixels[y * cropWidth + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap frame = Bitmap.createBitmap(pixels, cropWidth, cropHeight, Bitmap.Config.ARGB_8888);
        if (frame.getWidth() == width && frame.getHeight() == height) {
            return frame;
        }
        Bitmap scaled = scaleDown(frame, width, height);
        frame.recycle();
        return scaled;
    }

    /**
     * Scales with filtering, halving at most each step so that every source pixel counts and the
     * result doesn't alias.
     */
    private static Bitmap scaleDown(Bitmap bitmap, int width, int height) {
        Bitmap current = bitmap;
        while (current.getWidth() > 2 * width || current.getHeight() > 2 * height) {
            Bitmap half =
                    Bitmap.createScaledBitmap(
                            current,
                            Math.max(width, current.getWidth() / 2),
                            Math.max(height, current.getHeight() / 2),
                            true);
            if (current != bitmap) {
                current.recycle();
            }
            current = half;
        }
        Bitmap result = Bitmap.createScaledBitmap(current, width, height, true);
        if (current != bitmap && current != result) {
            current.recycle();
        }
        return result;
    }

    private static byte[] toArray(ByteBuffer buffer) {
        ByteBuffer source = buffer.duplicate();
        source.rewind();
        byte[] data = new byte[source.remaining()];
        source.get(data);
        return data;
    }

    private static int clamp(float value) {
        return value < 0 ? 0 : value > 255 ? 255 : (int) value;
    }
}
