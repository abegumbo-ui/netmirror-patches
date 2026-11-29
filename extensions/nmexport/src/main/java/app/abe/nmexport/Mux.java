package app.abe.nmexport;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Copies the video/audio tracks of several container files (TS, fragmented MP4, WebM...) into one MP4, no re-encoding. */
final class Mux {
    private Mux() {
    }

    private static final class Src {
        MediaExtractor ex;
        int[] trackMap; // extractor track -> muxer track, -1 when not copied
    }

    static void toMp4(List<File> inputs, FileDescriptor out) throws IOException {
        MediaMuxer muxer = null;
        List<Src> srcs = new ArrayList<>();
        boolean started = false;
        try {
            muxer = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int videoAdded = 0;
            int audioAdded = 0;
            int maxInput = 2 << 20;
            for (File f : inputs) {
                Src s = new Src();
                s.ex = new MediaExtractor();
                srcs.add(s);
                s.ex.setDataSource(f.getAbsolutePath());
                int n = s.ex.getTrackCount();
                s.trackMap = new int[n];
                for (int t = 0; t < n; t++) {
                    s.trackMap[t] = -1;
                    MediaFormat fmt = s.ex.getTrackFormat(t);
                    String mime = fmt.getString(MediaFormat.KEY_MIME);
                    if (mime == null) {
                        continue;
                    }
                    L.i("  track " + f.getName() + "#" + t + " " + fmt);
                    boolean video = mime.startsWith("video/");
                    boolean audio = mime.startsWith("audio/");
                    if (!video && !audio) {
                        continue;
                    }
                    try {
                        s.trackMap[t] = muxer.addTrack(fmt);
                        s.ex.selectTrack(t);
                        if (video) {
                            videoAdded++;
                        } else {
                            audioAdded++;
                        }
                        if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInput = Math.max(maxInput, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                        }
                    } catch (RuntimeException e) {
                        L.w("track " + mime + " cannot go into an MP4", e);
                        if (video) {
                            throw new IOException("video codec " + mime + " is not supported in MP4");
                        }
                    }
                }
            }
            if (videoAdded + audioAdded == 0) {
                throw new IOException("no audio or video tracks found");
            }
            muxer.start();
            started = true;

            long base = Long.MAX_VALUE;
            for (Src s : srcs) {
                if (s.ex.getSampleTrackIndex() >= 0) { // negative times are real (encoder priming); only the track index says "end"
                    base = Math.min(base, s.ex.getSampleTime());
                }
            }
            if (base == Long.MAX_VALUE) {
                base = 0;
            }

            L.i("  base time " + base + " us");
            long[] written = new long[16];
            ByteBuffer buf = ByteBuffer.allocate(Math.min(maxInput + 4096, 48 << 20));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                Src next = null;
                long best = Long.MAX_VALUE;
                for (Src s : srcs) {
                    if (s.ex.getSampleTrackIndex() < 0) {
                        continue;
                    }
                    long t = s.ex.getSampleTime();
                    if (t < best) {
                        best = t;
                        next = s;
                    }
                }
                if (next == null) {
                    break;
                }
                int track = next.ex.getSampleTrackIndex();
                int size;
                while (true) {
                    try {
                        buf.clear();
                        size = next.ex.readSampleData(buf, 0);
                        break;
                    } catch (IllegalArgumentException tooSmall) {
                        if (buf.capacity() >= (64 << 20)) {
                            throw new IOException("sample larger than 64 MB");
                        }
                        buf = ByteBuffer.allocate(buf.capacity() * 2);
                    }
                }
                if (size < 0) {
                    break;
                }
                int mapped = track >= 0 && track < next.trackMap.length ? next.trackMap[track] : -1;
                if (mapped >= 0) {
                    info.set(0, size, Math.max(0, best - base),
                            (next.ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    muxer.writeSampleData(mapped, buf, info);
                    if (mapped < written.length) {
                        written[mapped]++;
                    }
                }
                next.ex.advance();
            }
            L.i("  samples written per muxer track: " + java.util.Arrays.toString(java.util.Arrays.copyOf(written, Math.max(2, videoAdded + audioAdded))));
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("mux failed: " + e, e);
        } finally {
            for (Src s : srcs) {
                try {
                    s.ex.release();
                } catch (RuntimeException ignored) {
                    // already gone
                }
            }
            if (muxer != null) {
                try {
                    if (started) {
                        muxer.stop();
                    }
                } catch (RuntimeException ignored) {
                    // nothing was written
                }
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                    // already gone
                }
            }
        }
    }
}
