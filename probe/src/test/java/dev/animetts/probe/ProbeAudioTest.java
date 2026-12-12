package dev.animetts.probe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ProbeAudioTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void deliveryCountsOnlyPriorSamplesAndKeepsWorstGap() {
        ProbeAudio audio = new ProbeAudio(24000);
        audio.accept(500, new byte[0]);
        audio.accept(3000, new byte[4800]);
        audio.accept(3150, new byte[4800]);
        audio.accept(3375, new byte[4800]);
        audio.accept(3380, new byte[4800]);
        ProbeAudio.Sample sample = audio.snapshot();
        assertEquals(4, sample.chunks());
        assertEquals(3000, sample.firstMs());
        assertEquals(3380, sample.lastMs());
        assertEquals(400, sample.durationMs());
        assertEquals(225, sample.maxGapMs());
        assertEquals(175, sample.deficitMs());
        assertEquals(0, sample.peak());
    }

    @Test public void queuedPcmCanCoverLongCallbackInterval() {
        ProbeAudio audio = new ProbeAudio(44100);
        audio.accept(100, new byte[44100]);
        audio.accept(102, new byte[44100]);
        audio.accept(990, new byte[]{0, -128});
        assertEquals(888, audio.snapshot().maxGapMs());
        assertEquals(0, audio.snapshot().deficitMs());
        assertEquals(32768, audio.snapshot().peak());
        audio.accept(995, new byte[]{1});
        assertTrue(audio.snapshot().unaligned());
    }

    private static byte[] headerAndData() {
        return ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x46464952).putInt(40).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(24000)
                .putInt(48000).putShort((short) 2).putShort((short) 16)
                .putInt(0x61746164).putInt(4).putInt(0x04030201).array();
    }

    @Test public void validatesHeaderAndMatchesPcmIndependentOfFilename() throws IOException {
        File wav = temp.newFile("example.mp3");
        ProbeAudio audio = new ProbeAudio(24000);
        Files.write(wav.toPath(), headerAndData());
        audio.accept(0, new byte[]{1, 2});
        assertEquals("callback_length_mismatch", ProbeAudio.inspect(wav, audio.snapshot()));
        audio.accept(1, new byte[]{3, 4});
        assertEquals("RIFF_WAVE_PCM16", ProbeAudio.inspect(wav, audio.snapshot()));
        byte[] corrupt = headerAndData();
        corrupt[45]++;
        Files.write(wav.toPath(), corrupt);
        assertEquals("callback_pcm_mismatch", ProbeAudio.inspect(wav, audio.snapshot()));
    }

    @Test public void rejectsPartialAndIncorrectlyEncodedOutput() throws IOException {
        ProbeAudio.Sample sample = new ProbeAudio(24000).snapshot();
        File wav = temp.newFile("incomplete.wav");
        assertEquals("empty", ProbeAudio.inspect(wav, sample));
        Files.write(wav.toPath(), new byte[43]);
        assertEquals("short_header", ProbeAudio.inspect(wav, sample));
        Files.write(wav.toPath(), new byte[1024]);
        assertEquals("missing_riff", ProbeAudio.inspect(wav, sample));
        byte[] corrupt = headerAndData();
        corrupt[40] = 8;
        Files.write(wav.toPath(), corrupt);
        assertEquals("invalid_size", ProbeAudio.inspect(wav, sample));
        for (int field : new int[]{20, 22, 24, 28, 32, 34}) {
            corrupt = headerAndData();
            corrupt[field]++;
            Files.write(wav.toPath(), corrupt);
            assertEquals("unexpected_pcm_format", ProbeAudio.inspect(wav, sample));
        }
    }
}
