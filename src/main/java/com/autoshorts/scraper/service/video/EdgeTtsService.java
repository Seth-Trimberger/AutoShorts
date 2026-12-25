package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.util.ProcessRunner;
import java.nio.file.*;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public record EdgeTtsService(AutoShortsProperties properties) {
    public void generate(Path output, String text, VoiceResolver.Voice voice) throws Exception {
        Path script = Files.createTempFile("narration-", ".txt");
        try {
            Files.writeString(script, text);
            ProcessRunner.run(List.of(
                properties.getTts().getEdgeTtsCommand(), "--voice", voice.id(),
                "--file", script.toString(), "--write-media", output.toString()
            ), 30);
        } finally {
            Files.deleteIfExists(script);
        }
    }
}
