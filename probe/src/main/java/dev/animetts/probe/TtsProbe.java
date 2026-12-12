package dev.animetts.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Independent Android client. Contains no service implementation or inference library. */
public final class TtsProbe extends Instrumentation {
    private Bundle args;

    private record ProbeOptions(Bundle request, boolean speak, boolean mediaPlayer, boolean cancelAfterPcm,
                                boolean expectError, boolean invalidRequest, int timeoutSeconds, int sampleRate) {}

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        TextToSpeech engine = null;
        int result = Activity.RESULT_CANCELED;
        try {
            CountDownLatch bound = new CountDownLatch(1);
            AtomicReference<Integer> bindResult = new AtomicReference<>();
            engine = new TextToSpeech(getTargetContext(), status -> {
                bindResult.set(status);
                bound.countDown();
            }, "dev.animetts");
            require(bound.await(45, TimeUnit.SECONDS) && bindResult.get() == TextToSpeech.SUCCESS,
                    "Could not initialize Android TTS");
            require(engine.getEngines().stream().anyMatch(e -> "dev.animetts".equals(e.name)),
                    "Anime TTS service is missing");
            String wanted = args.getString("voice", "");
            Set<Voice> voices = engine.getVoices();
            require(voices != null && !voices.isEmpty(), "No available voice; install model and activate a profile");
            String defaultName = null;
            if (engine.setLanguage(Locale.JAPAN) >= TextToSpeech.LANG_AVAILABLE && engine.getVoice() != null)
                defaultName = engine.getVoice().getName();
            final String selected = wanted.isEmpty() ? defaultName : wanted;
            Voice voice = selectVoice(voices, selected);
            require(engine.setVoice(voice) == TextToSpeech.SUCCESS, "Could not select offline voice");
            report.putString("voice", voice.getName().startsWith("active:") ? voice.getName()
                    : "explicit:" + voice.getLocale().toLanguageTag());
            String text = args.getString("text", "三百二十メートル先、次の信号を右折してください。");
            boolean cancel = flag("cancel");
            String mode = args.getString("mode", "file");
            boolean speak = mode.equals("speak");
            require(speak || mode.equals("file"), "Mode must be file or speak");
            String extension = args.getString("extension", "wav");
            require("wav".equals(extension) || "mp3".equals(extension), "Extension must be wav or mp3");
            require(!speak || !flag("mediaPlayer"), "MediaPlayer requires file mode");
            report.putString("mode", mode);
            if (!speak) report.putString("extension", extension);
            boolean invalid = flag("invalidRequest");
            boolean expectError = invalid || flag("expectError");
            if (invalid) text = " ";
            String followup = args.getString("followup");
            String alternate = args.getString("followupVoice");
            require(alternate == null || followup != null, "Follow-up voice requires follow-up text");
            Voice followupVoice = alternate == null ? voice : selectVoice(voices, alternate);
            if (followup != null) {
                require(!cancel, "Follow-up timing requires a completed first request");
                require(!followup.trim().isEmpty() && !followup.trim().equals(text.trim()),
                        "Follow-up text must be nonempty and different from the first request");
            }
            boolean cancelAfterPcm = flag("cancelAfterPcm");
            require(!cancelAfterPcm || cancel, "Cancel after PCM requires cancellation");
            require(!expectError || (!cancel && followup == null), "Error test requires an isolated request");
            int repetitions = Integer.parseInt(args.getString("repetitions", "1"));
            require(repetitions >= 1 && repetitions <= 12, "Repetitions must be from 1 to 12");
            Bundle request = new Bundle();
            if (!flag("plain")) {
                request.putBoolean("dev.animetts.fishOnly", true);
                for (String key : new String[]{"trace", "bypassCache", "modularOnly", "navigationPreview"})
                    request.putBoolean("dev.animetts." + key, flag(key));
            } else {
                require(!flag("bypassCache") && !flag("modularOnly") && !flag("trace") && !flag("navigationPreview"),
                        "Plain mode excludes debug extras");
            }
            if (speak && !flag("audible")) request.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f);
            if (!speak && "mp3".equals(extension)) {
                // Exercise documented Android parameters used by the public HERE spatial example.
                // They control the file request only. Actual player output remains muted.
                request.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
                request.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
            }
            if (args.containsKey("rate"))
                require(engine.setSpeechRate(Float.parseFloat(args.getString("rate"))) == TextToSpeech.SUCCESS,
                        "Could not set speech rate");
            if (args.containsKey("pitch"))
                require(engine.setPitch(Float.parseFloat(args.getString("pitch"))) == TextToSpeech.SUCCESS,
                        "Could not set pitch");
            ProbeOptions options = new ProbeOptions(request, speak, flag("mediaPlayer"), cancelAfterPcm, expectError, invalid,
                    Integer.parseInt(args.getString("timeout", "240")), Integer.parseInt(args.getString("sampleRate", "44100")));
            File files = getTargetContext().getFilesDir();
            String filename = args.getString("outputPrefix", "probe");
            require(filename.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,39}"), "Invalid output prefix");
            for (int pass = 1; pass <= repetitions; pass++) {
                String suffix = pass == 1 ? "" : "-" + pass;
                String prefix = pass == 1 ? "" : "repeat_" + pass + "_";
                if (pass > 1 && alternate != null) {
                    require(engine.setVoice(voice) == TextToSpeech.SUCCESS, "Could not restore first voice");
                }
                synthesize(engine, text, new File(files, filename + suffix + "." + extension), cancel, options, prefix, report);
                if (followup != null) {
                    if (alternate != null) {
                        require(engine.setVoice(followupVoice) == TextToSpeech.SUCCESS, "Could not select follow-up voice");
                    }
                    synthesize(engine, followup, new File(files, filename + "-followup" + suffix + "." + extension),
                            false, options, prefix + "followup_", report);
                }
            }
            result = Activity.RESULT_OK;
        } catch (Exception e) {
            report.putString("failure", e.toString());
        } finally {
            if (engine != null) engine.shutdown();
            finish(result, report);
        }
    }

    private boolean flag(String name) { return "true".equalsIgnoreCase(args.getString(name, "")); }

    private static Voice selectVoice(Set<Voice> voices, String name) {
        Voice voice = voices.stream().filter(v -> v.getName().equals(name)).findFirst().orElseThrow(
                () -> new IllegalStateException("Requested voice unavailable"));
        require(voice.getName().matches("(active|[0-9a-fA-F-]{36}):(ja-JP|en-US|nl-NL)"), "Unexpected engine voice");
        require(!voice.isNetworkConnectionRequired(), "Requested voice requires a network connection");
        return voice;
    }

    private static void synthesize(TextToSpeech engine, String text, File wav, boolean cancel, ProbeOptions options,
                                   String prefix, Bundle report) throws IOException, InterruptedException {
        String id = UUID.randomUUID().toString();
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch pcmOrTerminal = new CountDownLatch(1);
        AtomicReference<String> terminal = new AtomicReference<>("timeout");
        AtomicLong startCallback = new AtomicLong();
        AtomicLong begin = new AtomicLong();
        AtomicReference<String> format = new AtomicReference<>();
        AtomicLong terminalTime = new AtomicLong();
        ProbeAudio audio = new ProbeAudio(options.sampleRate());
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {
                if (id.equals(utteranceId)) startCallback.compareAndSet(0, SystemClock.elapsedRealtime());
            }
            @Override public void onBeginSynthesis(String utteranceId, int rate, int encoding, int channels) {
                if (id.equals(utteranceId)) {
                    begin.compareAndSet(0, SystemClock.elapsedRealtime());
                    format.set(rate + "/" + encoding + "/" + channels);
                }
            }
            @Override public void onAudioAvailable(String utteranceId, byte[] data) {
                if (id.equals(utteranceId) && data.length > 0) {
                    audio.accept(SystemClock.elapsedRealtime(), data);
                    pcmOrTerminal.countDown();
                }
            }
            private void end(String other, String state) {
                if (id.equals(other) && terminalTime.compareAndSet(0, SystemClock.elapsedRealtime())) {
                    terminal.set(state);
                    finished.countDown();
                    pcmOrTerminal.countDown();
                }
            }
            @Override public void onDone(String other) { end(other, "done"); }
            @Override public void onError(String other) { end(other, "error"); }
            @Override public void onError(String other, int code) { end(other, "error " + code); }
            @Override public void onStop(String other, boolean interrupted) { end(other, "stopped"); }
        });
        long start = SystemClock.elapsedRealtime();
        int accepted = options.speak()
                ? engine.speak(text, TextToSpeech.QUEUE_FLUSH, options.request(), id)
                : engine.synthesizeToFile(text, options.request(), wav, id);
        require(accepted == TextToSpeech.SUCCESS, "Platform rejected synthesis request");
        long cancelAt = 0;
        if (cancel) {
            if (options.cancelAfterPcm()) {
                pcmOrTerminal.await(Math.max(1, options.timeoutSeconds()), TimeUnit.SECONDS);
            } else SystemClock.sleep(100);
            if (terminalTime.get() == 0) {
                cancelAt = SystemClock.elapsedRealtime();
                require(engine.stop() == TextToSpeech.SUCCESS, "Stop was rejected");
            }
        }
        boolean completed = finished.await(cancel ? 20 : Math.max(1, options.timeoutSeconds()), TimeUnit.SECONDS);
        report.putString(prefix + "callback", completed ? terminal.get() : "timeout");
        report.putLong(prefix + "total_ms", (completed ? terminalTime.get() : SystemClock.elapsedRealtime()) - start);
        if (begin.get() != 0) {
            report.putLong(prefix + "begin_ms", begin.get() - start);
            report.putString(prefix + "callback_hz_encoding_channels", format.get());
        }
        if (startCallback.get() != 0) report.putLong(prefix + "start_callback_ms", startCallback.get() - start);
        if (!completed) engine.stop();
        ProbeAudio.Sample sample = audio.snapshot();
        report.putLong(prefix + "pcm_bytes", sample.bytes());
        if (sample.chunks() != 0) {
            report.putLong(prefix + "first_pcm_ms", sample.firstMs() - start);
            report.putLong(prefix + "last_pcm_ms", sample.lastMs() - start);
            report.putInt(prefix + "pcm_chunks", sample.chunks());
            report.putInt(prefix + "pcm_peak", sample.peak());
            report.putLong(prefix + "duration_ms", sample.durationMs());
            report.putLong(prefix + "max_callback_gap_ms", sample.maxGapMs());
            report.putLong(prefix + "pcm_deficit_ms", sample.deficitMs());
        }
        String header = null;
        if (!options.speak()) {
            header = ProbeAudio.inspect(wav, sample);
            report.putString(prefix + "file_status", header);
            report.putLong(prefix + "wav_bytes", wav.length());
        }
        require(completed, prefix + "TTS timed out");
        if (cancel) {
            require(!options.cancelAfterPcm() || sample.chunks() != 0, prefix + "No PCM arrived before cancellation");
            require(cancelAt != 0, prefix + "Synthesis ended before cancellation with " + terminal.get());
            report.putLong(prefix + "cancel_to_callback_ms", terminalTime.get() - cancelAt);
            require("stopped".equals(terminal.get()), "Expected onStop, got " + terminal.get());
            return;
        }
        if (options.expectError()) {
            require(terminal.get().startsWith("error"), "Expected onError, got " + terminal.get());
            if (options.invalidRequest()) {
                require(terminal.get().equals("error " + TextToSpeech.ERROR_INVALID_REQUEST),
                        "Wrong error code for blank input");
                require(sample.bytes() == 0, "Audio emitted for invalid input");
            }
            return;
        }
        require("done".equals(terminal.get()), prefix + "Synthesis ended with " + terminal.get());
        require(startCallback.get() != 0, prefix + "No onStart");
        require((options.sampleRate() + "/" + AudioFormat.ENCODING_PCM_16BIT + "/1").equals(format.get()),
                prefix + "Unexpected onBeginSynthesis format");
        require(sample.chunks() != 0 && !sample.unaligned() && sample.peak() > 0, prefix + "Missing, partial or silent PCM");
        report.putInt(prefix + "sample_rate", options.sampleRate());
        if (!options.speak()) {
            require("RIFF_WAVE_PCM16".equals(header), prefix + "Invalid file output");
            if (options.mediaPlayer()) playMuted(wav, sample.durationMs(), prefix, report);
        }
    }

    private static void playMuted(File wav, long durationMs, String prefix, Bundle report)
            throws IOException, InterruptedException {
        long metadataMs = -1;
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(wav.getAbsolutePath());
            String value = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (value != null) metadataMs = Long.parseLong(value);
        } catch (RuntimeException e) {
            // Still test playback in case the metadata reader alone fails to identify the format.
            report.putString(prefix + "metadata_error", e.getClass().getSimpleName());
        } finally {
            metadata.release();
        }
        report.putLong(prefix + "metadata_duration_ms", metadataMs);
        MediaPlayer player = new MediaPlayer();
        CountDownLatch prepared = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<String> error = new AtomicReference<>();
        try {
            player.setOnPreparedListener(mp -> prepared.countDown());
            player.setOnCompletionListener(mp -> finished.countDown());
            player.setOnErrorListener((mp, what, extra) -> {
                error.set(what + "/" + extra);
                prepared.countDown();
                finished.countDown();
                return true;
            });
            long start = SystemClock.elapsedRealtime();
            player.setDataSource(wav.getAbsolutePath());
            player.prepareAsync();
            require(prepared.await(15, TimeUnit.SECONDS) && error.get() == null,
                    "MediaPlayer failed to prepare " + error.get());
            report.putLong(prefix + "media_prepare_ms", SystemClock.elapsedRealtime() - start);
            int measured = player.getDuration();
            report.putInt(prefix + "media_duration_ms", measured);
            require(measured > 0 && Math.abs(measured - durationMs) <= 50, "MediaPlayer duration mismatch");
            player.setVolume(0f, 0f);
            player.start();
            require(finished.await(durationMs + 10000, TimeUnit.MILLISECONDS) && error.get() == null,
                    "MediaPlayer failed to finish " + error.get());
            report.putString(prefix + "media_player", "completed_muted");
            require(metadataMs > 0 && Math.abs(metadataMs - durationMs) <= 50, "Metadata duration mismatch");
        } finally {
            player.release();
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }
}
