package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class ScriptCaptionAligner {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final int LOOKAHEAD = 16;

    private final AutoShortsProperties properties;
    private final CaptionPolishStrategy captionPolishStrategy;

    public ScriptCaptionAligner(AutoShortsProperties properties, CaptionPolishStrategy captionPolishStrategy) {
        this.properties = properties;
        this.captionPolishStrategy = captionPolishStrategy;
    }

    public List<CaptionCue> buildCues(Path whisperJson, String narrationScript) throws IOException {
        if (narrationScript == null || narrationScript.isBlank()) return List.of();
        var words = List.of(narrationScript.strip().split("\\s+"));
        var spoken = new ArrayList<Word>();
        double end = 0;
        for (JsonNode segment : MAPPER.readTree(whisperJson.toFile()).path("segments")) {
            end = Math.max(end, segment.path("end").asDouble());
            for (JsonNode item : segment.path("words")) {
                String key = normalize(item.path("word").asText(""));
                double start = item.path("start").asDouble(-1);
                double stop = item.path("end").asDouble(-1);
                if (key.isEmpty() || !Double.isFinite(start) || start < 0 || stop <= start || !Double.isFinite(stop)) continue;
                if (!spoken.isEmpty()) start = Math.max(start, spoken.get(spoken.size() - 1).end());
                if (stop <= start) continue;
                spoken.add(new Word(key, start, stop));
                end = Math.max(end, stop);
            }
        }
        if (!Double.isFinite(end) || end <= 0) throw new IOException("Whisper returned no usable speech timing.");
        Word[] timing = align(words, spoken, end);
        return captionPolishStrategy.polish(chunk(words, timing), narrationScript);
    }

    private static String normalize(String word) {
        return NON_WORD.matcher(word.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // Keep timestamps for matching words. Only interpolate the interval between adjacent matches
    // when speech recognition changes a word, splits it ("5am" -> "5 a .m.") or merges several.
    private static Word[] align(List<String> words, List<Word> spoken, double end) {
        var keys = words.stream().map(ScriptCaptionAligner::normalize).toList();
        var timing = new Word[words.size()];
        int i = 0;
        int j = 0;
        while (i < keys.size() && j < spoken.size()) {
            if (keys.get(i).equals(spoken.get(j).key())) {
                timing[i++] = spoken.get(j++);
                continue;
            }
            Match next = joinedMatch(keys, i, spoken, j);
            if (next == null) next = nextMatch(keys, i, spoken, j);
            if (next == null) {
                // A final substitution or split has no following match to anchor it.
                if (keys.size() - i < LOOKAHEAD && spoken.size() - j < LOOKAHEAD) {
                    spread(timing, i, keys.size(), spoken.get(j).start(), spoken.get(spoken.size() - 1).end());
                    break;
                }
                // Advance through a long noisy stretch without allocating a story-sized edit matrix.
                i++;
                j++;
                continue;
            }
            if (next.script() > i && next.speech() > j) {
                spread(timing, i, next.script(), spoken.get(j).start(), spoken.get(next.speech() - 1).end());
            }
            i = next.script();
            j = next.speech();
        }
        // Missing words have no duration of their own. Borrow only the adjacent interval
        // when the recognizer left no gap, keeping the following phrase at its original time.
        for (int first = 0; first < timing.length;) {
            if (timing[first] != null) {
                first++;
                continue;
            }
            int stop = first + 1;
            while (stop < timing.length && timing[stop] == null) stop++;
            double left = first == 0 ? 0 : timing[first - 1].end();
            double right = stop == timing.length ? end : timing[stop].start();
            if (right - left < 0.04 * (stop - first)) {
                if (first > 0) left = timing[--first].start();
                else if (stop < timing.length) right = timing[stop++].end();
            }
            spread(timing, first, stop, left, right);
            first = stop;
        }
        return timing;
    }

    // A hyphen, acronym or contraction can change token boundaries without changing the
    // letters. Match it directly so consecutive split/merged words keep any pause between them.
    private static Match joinedMatch(List<String> script, int i, List<Word> spoken, int j) {
        String written = script.get(i);
        String heard = spoken.get(j).key();
        if (written.isEmpty()) return null;
        for (int a = i + 1; a < Math.min(i + LOOKAHEAD, script.size()) && heard.startsWith(written); a++) {
            written += script.get(a);
            if (written.equals(heard)) return new Match(a + 1, j + 1);
        }
        written = script.get(i);
        for (int b = j + 1; b < Math.min(j + LOOKAHEAD, spoken.size()) && written.startsWith(heard); b++) {
            heard += spoken.get(b).key();
            if (heard.equals(written)) return new Match(i + 1, b + 1);
        }
        return null;
    }

    private static Match nextMatch(List<String> script, int i, List<Word> spoken, int j) {
        // Prefer a run of consecutive matches over an isolated repeated word such as "the".
        Match best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int a = i; a < Math.min(i + LOOKAHEAD, script.size()); a++) {
            for (int b = j; b < Math.min(j + LOOKAHEAD, spoken.size()); b++) {
                int run = 0;
                while (run < 4 && a + run < script.size() && b + run < spoken.size()
                    && script.get(a + run).equals(spoken.get(b + run).key())) run++;
                if (run == 0) {
                    if (a == i || b == j || joinedMatch(script, a, spoken, b) == null) continue;
                    run = 1;
                }
                int score = 2 * run - (a - i) - (b - j);
                if (score > bestScore) {
                    bestScore = score;
                    best = new Match(a, b);
                }
            }
        }
        return best;
    }

    private static void spread(Word[] timing, int first, int stop, double start, double end) {
        double step = (end - start) / (stop - first);
        for (int k = first; k < stop; k++) {
            timing[k] = new Word("", start + step * (k - first), k + 1 == stop ? end : start + step * (k + 1 - first));
        }
    }

    private List<CaptionCue> chunk(List<String> words, Word[] timing) {
        int maxWords = Math.max(1, properties.getCaptions().getMaxWordsPerChunk());
        int maxChars = properties.getCaptions().getMaxCharsPerLine();
        List<CaptionCue> cues = new ArrayList<>();
        int first = 0;
        int length = 0;
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i);
            int count = i - first + 1;
            length += word.length() + (count > 1 ? 1 : 0);
            boolean last = i + 1 == words.size();
            boolean pause = !last && timing[i + 1].start() - timing[i].end() >= 0.8;
            boolean atLimit = count >= maxWords || (!last && length + 1 + words.get(i + 1).length() > maxChars);
            if (!last && !pause && !atLimit && !endsSentence(word) && !(word.endsWith(",") && count >= 3)) continue;

            // Avoid flashing a single trailing word when a sentence just exceeds the chunk limit.
            if (atLimit && !last && !pause && !endsSentence(word) && count >= 4 && endsSentence(words.get(i + 1))) {
                i--;
            }
            double start = timing[first].start();
            double end = timing[i].end();
            if (i + 1 < words.size()) end = Math.min(timing[i + 1].start(), Math.max(end + 0.15, start + 0.7));
            cues.add(new CaptionCue(String.join(" ", words.subList(first, i + 1)), start, end));
            first = i + 1;
            length = 0;
        }
        return cues;
    }

    private static boolean endsSentence(String word) {
        return word.endsWith(".") || word.endsWith("!") || word.endsWith("?");
    }

    private record Word(String key, double start, double end) {}
    private record Match(int script, int speech) {}
}
