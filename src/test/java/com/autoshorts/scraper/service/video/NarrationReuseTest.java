package com.autoshorts.scraper.service.video;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.config.CaptionMode;
import com.autoshorts.scraper.service.MediaFiles;
import com.autoshorts.scraper.service.TokenSource;
import com.autoshorts.scraper.util.ProcessRunner;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NarrationReuseTest {
    private final AutoShortsProperties config = new AutoShortsProperties();
    private final String script = "I saw it.";
    private final String id = "story123";

    private WhisperCaptionService captioner() {
        return new WhisperCaptionService(config, new CaptionPostProcessor(),
            new ScriptCaptionAligner(config, new NoOpCaptionPolishStrategy()));
    }

    @Test
    void replacementReusesSpeechAndTimingsButNewAudioIsRealigned(@TempDir Path dir) throws Exception {
        config.getAssets().setAudioDir(dir.toString());
        config.getAssets().setCaptionsDir(dir.toString());
        var tokens = mock(TokenSource.class);
        when(tokens.elevenLabsKey()).thenReturn("fake");
        var resolver = new VoiceResolver(config, tokens, "unused");
        var sawyer = resolver.require("eleven:sawyer");
        var jade = resolver.require("eleven:jade");
        var provider = mock(ElevenLabsSpeech.class);
        when(provider.generate(sawyer, List.of(script), 0)).thenReturn("first".getBytes());
        when(provider.generate(jade, List.of(script), 0)).thenReturn("second".getBytes());
        var count = new AtomicInteger();
        try (var mix = mockStatic(NarrationService.class); var processes = mockStatic(ProcessRunner.class)) {
            mix.when(() -> NarrationService.finish(anyString(), anyList(), any())).thenAnswer(call -> {
                List<Path> sources = call.getArgument(1);
                return Files.copy(sources.get(0), (Path) call.getArgument(2), StandardCopyOption.REPLACE_EXISTING);
            });
            processes.when(() -> ProcessRunner.run(anyList(), eq(60L))).thenAnswer(call -> {
                List<String> args = call.getArgument(0);
                count.incrementAndGet();
                Path input = Path.of(args.get(1));
                assertEquals(config.getAssets().audioPath(id), input);
                Path out = Path.of(args.get(args.indexOf("--output_dir") + 1));
                // Deliberately misrecognize a word. Script-aligned subtitles must keep the actual script.
                double end = Files.readString(input).equals("first") ? 1.0 : 2.0;
                Files.writeString(out.resolve(id + ".json"),
                    "{\"segments\":[{\"text\":\"I sew it.\",\"start\":0,\"end\":" + end + "}]}");
                return null;
            });
            var tts = new NarrationService(config, resolver, null, provider);
            Path audio = tts.synthesize(id, script, sawyer.id());
            Path srt = captioner().generateCaptions(id, audio, script);
            String original = Files.readString(srt);
            assertTrue(original.contains(script));
            assertTrue(original.contains("00:00:01,000"));
            assertEquals(new NarrationCache.Status(true, true), NarrationCache.status(config, id, sawyer, script));
            assertFalse(NarrationCache.status(config, id, jade, script).audio());
            assertFalse(NarrationCache.status(config, id, sawyer, "Edited.").audio());

            config.getVideo().setCaptionFontSize(36);
            config.getAssets().setBackgroundsDir("different-backgrounds");
            var restarted = new NarrationService(config, resolver, null, provider);
            Path same = restarted.synthesize(id, script, sawyer.id());
            assertEquals(original, Files.readString(captioner().generateCaptions(id, same, script)));
            verify(provider, times(1)).generate(eq(sawyer), anyList(), anyInt());
            assertEquals(1, count.get());

            Path changed = restarted.synthesize(id, script, jade.id());
            assertEquals(new NarrationCache.Status(true, false), NarrationCache.status(config, id, jade, script));
            String retimed = Files.readString(captioner().generateCaptions(id, changed, script));
            assertTrue(retimed.contains(script));
            assertTrue(retimed.contains("00:00:02,000"));
            assertEquals(2, count.get());

            Files.writeString(srt, "damaged");
            assertFalse(NarrationCache.status(config, id, jade, script).captions());
            assertEquals(retimed, Files.readString(captioner().generateCaptions(id, changed, script)));
            assertEquals(3, count.get());
            config.getCaptions().setMaxWordsPerChunk(1);
            assertFalse(NarrationCache.status(config, id, jade, script).captions());
            config.getCaptions().setMaxWordsPerChunk(6);
            config.getWhisper().setModel("small");
            assertFalse(NarrationCache.status(config, id, jade, script).captions());
            config.getWhisper().setModel("base");
            config.getCaptions().setMode(CaptionMode.BLOCK);
            assertFalse(NarrationCache.status(config, id, jade, script).captions());
            verify(provider, times(1)).generate(eq(jade), anyList(), anyInt());
            Story story = new Story();
            story.setRedditId(id);
            new MediaFiles(config).remove(story);
            try (var files = Files.list(dir)) {
                assertEquals(List.of(), files.toList());
            }
        }
    }

    @Test
    void whisperCannotReuseStaleOutputOnFailure(@TempDir Path dir) throws Exception {
        config.getAssets().setCaptionsDir(dir.toString());
        Path audio = Files.writeString(dir.resolve(id + ".mp3"), "changed");
        Path old = Files.writeString(dir.resolve(id + ".srt"), "previous");
        Files.writeString(dir.resolve(id + ".json"), "{\"segments\":[{\"end\":2}]}");
        try (var ignored = mockStatic(ProcessRunner.class)) {
            assertThrows(IllegalStateException.class, () -> captioner().generateCaptions(id, audio, script));
            assertEquals("previous", Files.readString(old));
            assertFalse(Files.exists(NarrationCache.receipt(old)));
        }
    }
}
