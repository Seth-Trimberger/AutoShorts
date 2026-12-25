package com.autoshorts.scraper.service.video;

import static org.junit.jupiter.api.Assertions.*;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScriptCaptionAlignerTest {
    @TempDir Path directory;

    private record Word(String word, double start, double end) {}

    private List<CaptionCue> align(String text, int size, Word... words) throws IOException {
        var config = new AutoShortsProperties();
        config.getCaptions().setMaxWordsPerChunk(size);
        var input = directory.resolve("words.json");
        var segment = Map.of("words", words, "start", words[0].start(), "end", words[words.length - 1].end());
        new ObjectMapper().writeValue(input.toFile(), Map.of("segments", List.of(segment)));
        var cues = new ScriptCaptionAligner(config, new NoOpCaptionPolishStrategy()).buildCues(input, text);
        assertEquals(text, String.join(" ", cues.stream().map(CaptionCue::text).toList()));
        double previous = 0;
        for (var cue : cues) {
            assertTrue(cue.start() >= previous && cue.end() > cue.start(), cue.toString());
            previous = cue.end();
        }
        return cues;
    }

    @Test
    void splitTimeAndPunctuationPreserveTheNextPhrase() throws Exception {
        var cues = align("Around 5am on Saturdays, stop at the station.", 3,
            new Word(" around", 16, 17.44), new Word(" 5", 17.44, 17.86),
            new Word(" a", 17.86, 18.02), new Word(".m.", 18.02, 18.26),
            new Word("on", 18.34, 18.40), new Word("Saturdays,", 18.40, 19.16),
            new Word("stop", 19.52, 19.78), new Word("at", 19.78, 19.94),
            new Word("the", 19.94, 20.04), new Word("station.", 20.48, 20.94));
        assertEquals(16, cues.get(0).start());
        assertEquals(18.4, cues.get(1).start());
        assertEquals(19.94, cues.get(2).start());
    }

    @Test
    void hyphenatedWordsDoNotMoveLaterCaptionsAcrossPauses() throws Exception {
        var cues = align("A would-be friend. Then suddenly snapped.", 3,
            new Word("A", 0, .1), new Word("would", .1, .4), new Word("-be", .4, .5),
            new Word("friend", .5, .9), new Word("Then", 2.6, 2.8),
            new Word("suddenly", 2.8, 3.2), new Word("snapped", 3.2, 3.6));
        assertEquals(2.6, cues.get(1).start());
        assertTrue(cues.get(0).end() < 1.2);
    }

    @Test
    void equalWordCountsCanHideAnInsertionAndAnOmission() throws Exception {
        var cues = align("I really went home.", 1, new Word("I", 0, .25),
            new Word("went", .55, .9), new Word("straight", .9, 1.25), new Word("home", 1.25, 1.6));
        assertEquals(.55, cues.get(2).start());
        assertEquals(1.25, cues.get(3).start());
    }

    @Test
    void mergedWordsAndFinalAcronymStayLocal() throws Exception {
        var cues = align("All right. AITA?", 2, new Word("alright", 0, .5),
            new Word("A", 1.6, 1.7), new Word(".I", 1.7, 1.9),
            new Word(".T", 1.9, 2), new Word(".A.", 2, 2.2));
        assertEquals(1.6, cues.get(1).start());
        assertEquals(2.2, cues.get(1).end());
    }

    @Test
    void silenceInsideAnOverlongFirstWordDelaysOnlyThatCue() {
        var cues = List.of(new CaptionCue("Happened.", 80, 81.06),
            new CaptionCue("Everyone got home safely.", 81.06, 83.85),
            new CaptionCue("Next.", 84.8, 85.6));
        var adjusted = SpeechPauses.adjust(List.of("lavfi.silence_start=81.275", "lavfi.silence_end=82.196",
            "lavfi.silence_start=83.86", "lavfi.silence_end=84.75"), cues);
        assertEquals(cues.get(0), adjusted.get(0));
        assertEquals(82.156, adjusted.get(1).start(), .001);
        assertEquals(cues.get(1).end(), adjusted.get(1).end());
        assertEquals(cues.get(2), adjusted.get(2));
    }
}
