package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.util.ProcessRunner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Whisper sometimes includes the preceding silence in the first word of a sentence. */
public final class SpeechPauses {
    private SpeechPauses() {}

    public static List<CaptionCue> adjust(String ffmpeg, Path audio, List<CaptionCue> cues)
        throws IOException, InterruptedException {
        Path metadata = Files.createTempFile("autoshorts-pauses-", ".txt");
        try {
            try {
                ProcessRunner.run(List.of(
                    ffmpeg, "-nostdin", "-v", "error", "-i", audio.toString(),
                    "-af", "silencedetect=noise=-42dB:d=0.4,ametadata=mode=print:file=-",
                    "-f", "null", "-"
                ), 2, metadata);
            } catch (IOException e) {
                // Lightweight FFmpeg builds may lack the metadata filter. Keep the word timings.
                System.err.println("CAPTIONS: Silence detection unavailable. Using Whisper timestamps.");
                return cues;
            }
            return adjust(Files.readAllLines(metadata), cues);
        } finally {
            Files.deleteIfExists(metadata);
        }
    }

    static List<CaptionCue> adjust(List<String> metadata, List<CaptionCue> cues) {
        var result = new ArrayList<>(cues);
        int next = 0;
        double silence = -1;
        for (String line : metadata) {
            if (line.startsWith("lavfi.silence_start=")) {
                silence = Double.parseDouble(line.substring(line.indexOf('=') + 1));
            } else if (line.startsWith("lavfi.silence_end=") && silence >= 0) {
                double resume = Double.parseDouble(line.substring(line.indexOf('=') + 1));
                while (next < cues.size() && cues.get(next).start() < resume) {
                    CaptionCue cue = cues.get(next);
                    // Allow for small recognition errors on either side of a pause. Never move
                    // a caption past its end or move a correctly timed phrase into the pause.
                    if (cue.start() >= silence - 0.25 && cue.end() >= resume + 0.2) {
                        double start = Math.max(cue.start(), resume - 0.04);
                        result.set(next, new CaptionCue(cue.text(), start, cue.end()));
                    }
                    next++;
                }
                silence = -1;
            }
        }
        return result;
    }
}
