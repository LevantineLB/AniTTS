package dev.animetts.probe;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.zip.CRC32;

/** Mono PCM16 observations. Callback delivery is measurable here, speaker underruns are not. */
final class ProbeAudio {
    private final int rate;
    private final CRC32 crc = new CRC32();
    private int chunks, peak;
    private long bytes, firstMs, lastMs, maxGapMs, deficitMs;
    private boolean unaligned;

    record Sample(int rate, int chunks, long bytes, long firstMs, long lastMs, long maxGapMs,
                  long deficitMs, int peak, boolean unaligned, long crc) {
        long durationMs() { return bytes * 500 / rate; }
    }

    ProbeAudio(int rate) {
        if (rate <= 0) throw new IllegalArgumentException("Invalid sample rate");
        this.rate = rate;
    }

    synchronized void accept(long nowMs, byte[] pcm) {
        if (pcm.length == 0) return;
        if (chunks == 0) firstMs = nowMs;
        else maxGapMs = Math.max(maxGapMs, nowMs - lastMs);
        // Minimum additional startup delay if playback consumes PCM continuously from callback #1.
        // Include only audio available BEFORE the current callback. Retain the worst deficit.
        deficitMs = Math.max(deficitMs, nowMs - firstMs - bytes * 500 / rate);
        lastMs = nowMs;
        chunks++;
        bytes += pcm.length;
        unaligned |= (pcm.length & 1) != 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = (pcm[i] & 255) | (pcm[i + 1] << 8);
            peak = Math.max(peak, Math.abs(sample));
        }
        crc.update(pcm);
    }

    synchronized Sample snapshot() {
        return new Sample(rate, chunks, bytes, firstMs, lastMs, maxGapMs, deficitMs,
                peak, unaligned, crc.getValue());
    }

    /** Verify the 44-byte WAV layout used by Android FileSynthesisCallback independent of suffix. */
    static String inspect(File file, Sample callbacks) throws IOException {
        if (!file.exists()) return "absent";
        try (RandomAccessFile wav = new RandomAccessFile(file, "r")) {
            long length = wav.length();
            if (length == 0) return "empty";
            if (length < 44) return "short_header";
            if (wav.readInt() != 0x52494646) return "missing_riff";
            long riffBytes = Integer.toUnsignedLong(Integer.reverseBytes(wav.readInt()));
            if (wav.readInt() != 0x57415645 || wav.readInt() != 0x666d7420 ||
                    Integer.reverseBytes(wav.readInt()) != 16) return "invalid_wave_fmt";
            if (Short.reverseBytes(wav.readShort()) != 1 || Short.reverseBytes(wav.readShort()) != 1 ||
                    Integer.reverseBytes(wav.readInt()) != callbacks.rate() ||
                    Integer.reverseBytes(wav.readInt()) != callbacks.rate() * 2 ||
                    Short.reverseBytes(wav.readShort()) != 2 || Short.reverseBytes(wav.readShort()) != 16)
                return "unexpected_pcm_format";
            if (wav.readInt() != 0x64617461) return "missing_data";
            long dataBytes = Integer.toUnsignedLong(Integer.reverseBytes(wav.readInt()));
            if (riffBytes != length - 8 || dataBytes != length - 44 || dataBytes == 0 ||
                    (dataBytes & 1) != 0) return "invalid_size";
            if (dataBytes != callbacks.bytes()) return "callback_length_mismatch";
            CRC32 crc = new CRC32();
            byte[] buffer = new byte[8192];
            for (int n; (n = wav.read(buffer)) != -1;) crc.update(buffer, 0, n);
            return crc.getValue() == callbacks.crc() ? "RIFF_WAVE_PCM16" : "callback_pcm_mismatch";
        }
    }
}
