package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.util.ProcessRunner;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public record NarrationService(AutoShortsProperties properties, VoiceResolver voices,
                               EdgeTtsService edge, ElevenLabsSpeech eleven) implements TtsService {

    @Override
    public Path synthesize(String id, String text) throws Exception {
        return synthesize(id, text, null);
    }

    @Override
    public Path synthesize(String id, String text, String selection) throws Exception {
        var voice = voices.profile(voices.resolveVoice(selection));
        Path output = properties.getAssets().audioPath(id);
        Files.createDirectories(output.getParent());
        String fingerprint = NarrationCache.fingerprint(voice, text);
        if (NarrationCache.matches(output, fingerprint)) return output;
        var inputs = new ArrayList<Path>();
        Path processed = Files.createTempFile(output.getParent(), "mix-", ".mp3");
        try {
            var chunks = voice.paid() ? ElevenLabsSpeech.split(text) : List.of(text);
            for (int i = 0; i < chunks.size(); i++) {
                Path source = Files.createTempFile("voice-", ".mp3");
                inputs.add(source);
                if (voice.paid()) Files.write(source, eleven.generate(voice, chunks, i));
                else edge.generate(source, text, voice);
                if (Files.size(source) == 0) throw new IOException("No speech returned for " + voice.name());
            }
            finish(properties.getFfmpeg().getPath(), inputs, processed);
            return NarrationCache.store(processed, output, fingerprint);
        } finally {
            Files.deleteIfExists(processed);
            for (Path input : inputs) Files.deleteIfExists(input);
        }
    }

    // Process before Whisper so captions and the video use the exact same timeline.
    static void finish(String ffmpeg, List<Path> inputs, Path output) throws Exception {
        var command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-v", "error", "-y"));
        for (Path input : inputs) command.addAll(List.of("-i", input.toString()));
        String filter = "silenceremove=stop_periods=-1:stop_duration=0.28:stop_threshold=-50dB:stop_silence=0.24,"
            + "loudnorm=I=-16:TP=-1.5:LRA=9";
        if (inputs.size() > 1) filter = "concat=n=" + inputs.size() + ":v=0:a=1," + filter;
        command.addAll(List.of("-filter_complex", filter, "-ar", "44100", "-ac", "1",
            "-b:a", "192k", output.toString()));
        ProcessRunner.run(command, 10);
        MediaProbe.seconds(ffmpeg, output);
    }
}
