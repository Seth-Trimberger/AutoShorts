package com.autoshorts.scraper.service.video;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.util.ProcessRunner;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FullVideoTest {

    @Test
    void loopsShortBackgroundThroughEntireNarration(@TempDir Path dir) throws Exception {
        // Build agents without the optional media tools still run the API tests.
        for (String tool : List.of("ffmpeg", "ffprobe")) {
            assumeTrue(java.util.Arrays.stream(System.getenv("PATH").split(java.io.File.pathSeparator))
                .anyMatch(folder -> Files.isExecutable(Path.of(folder, tool))), tool + " missing");
        }
        var properties = new AutoShortsProperties();
        properties.getVideo().setWidth(90);
        properties.getVideo().setHeight(160);
        Path background = dir.resolve("background.mp4");
        Path silence = dir.resolve("silent.wav");
        Path output = dir.resolve("export/video.mp4");
        ProcessRunner.run(List.of("ffmpeg", "-nostdin", "-f", "lavfi", "-i",
            "color=size=90x160:rate=10:duration=2", "-c:v", "libx264", background.toString()), 1);
        ProcessRunner.run(List.of("ffmpeg", "-nostdin", "-f", "lavfi", "-i",
            "anullsrc=r=16000:cl=mono", "-t", "193.4", silence.toString()), 1);
        Story story = new Story();
        story.setCrop(true);
        new FfmpegAssemblyServiceImpl(properties).assembleVideo(background, silence, null, output, story);
        assertEquals(193.4, MediaProbe.seconds("ffmpeg", output), 0.1);
        try (var files = Files.list(output.getParent())) {
            assertEquals(List.of(output), files.toList());
        }
    }
}
