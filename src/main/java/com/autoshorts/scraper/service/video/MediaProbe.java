package com.autoshorts.scraper.service.video;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

public final class MediaProbe {

    private MediaProbe() {}

    public static double seconds(String ffmpeg, Path file) throws IOException, InterruptedException {
        Path sibling = Path.of(ffmpeg).resolveSibling("ffprobe");
        String command = Files.isExecutable(sibling) ? sibling.toString() : "ffprobe";
        Process process = new ProcessBuilder(
            command,
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            file.toString()
        )
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
        try {
            if (process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) {
                double seconds = Double.parseDouble(new String(process.getInputStream().readAllBytes()).trim());
                if (Double.isFinite(seconds) && seconds > 0) return seconds;
            }
        } finally {
            process.destroyForcibly();
        }
        throw new IOException("Could not measure the media duration with ffprobe.");
    }
}
