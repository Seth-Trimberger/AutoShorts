package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.service.video.NarrationCache;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public record MediaFiles(AutoShortsProperties properties) {
    public Path output() {
        return Path.of(properties.getAssets().getOutputDir(), UUID.randomUUID().toString(), "video.mp4");
    }

    public Path video(Story story, int requestedPart) {
        if (requestedPart != 1) throw new IllegalArgumentException("Only full videos are available.");
        if (count(story) != 1) throw new IllegalArgumentException(
            "Render this older story again to create one full video."
        );
        return storedFile(story, 1);
    }

    // Cleanup can still remove older exports when their owner deletes the story.
    private Path storedFile(Story story, int part) {
        if (story.getVideoPath() == null || part < 1 || part > count(story)) throw new IllegalArgumentException(
            "Video unavailable."
        );
        Path file = Path.of(story.getVideoPath());
        if (part > 1) file = file.resolveSibling("part-" + part + ".mp4");
        try {
            Path root = Path.of(properties.getAssets().getOutputDir()).toRealPath();
            if (
                file.toRealPath().startsWith(root) && Files.isRegularFile(file) && file.toString().endsWith(".mp4")
            ) return file;
        } catch (IOException ignored) {}
        throw new IllegalArgumentException("Video is missing. Render it again.");
    }

    public boolean available(Story story) {
        try {
            video(story, 1);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private int count(Story story) {
        return story.getParts() == null ? 1 : story.getParts();
    }

    // Only remove unreferenced render directories created by output(), never arbitrary user files.
    public int clean(java.util.List<Story> stories) throws IOException {
        Path root = Path.of(properties.getAssets().getOutputDir()).toRealPath();
        var referenced = new java.util.HashSet<Path>();
        for (Story story : stories) {
            if (story.getVideoPath() != null) {
                Path dir = Path.of(story.getVideoPath()).toAbsolutePath().normalize().getParent();
                if (Files.exists(dir)) referenced.add(dir.toRealPath());
            }
        }
        var cutoff = java.time.Instant.now().minus(java.time.Duration.ofDays(1));
        int count = 0;
        try (var entries = Files.list(root)) {
            for (Path dir : entries.toList()) {
                if (
                    !dir.getFileName().toString().matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}") ||
                    !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) ||
                    referenced.contains(dir) ||
                    Files.getLastModifiedTime(dir).toInstant().isAfter(cutoff)
                ) continue;
                try (var files = Files.list(dir)) {
                    var paths = files.toList();
                    if (
                        paths
                            .stream()
                            .anyMatch(
                                f ->
                                    !Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS) ||
                                    !f.getFileName().toString().matches("(video|part-[0-9]+)[.]mp4")
                            )
                    ) continue;
                    for (Path file : paths) Files.delete(file);
                }
                Files.delete(dir);
                count++;
            }
        }
        return count;
    }

    public void remove(Story story) throws IOException {
        for (int n = count(story); n > 0; n--) {
            try {
                Files.deleteIfExists(storedFile(story, n));
            } catch (IllegalArgumentException ignored) {}
        }
        if (story.getRedditId().matches("[A-Za-z0-9_-]+")) {
            var assets = properties.getAssets();
            Path audio = assets.audioPath(story.getRedditId());
            Files.deleteIfExists(audio);
            Files.deleteIfExists(NarrationCache.receipt(audio));
            Path subtitles = assets.captionPath(story.getRedditId());
            Files.deleteIfExists(subtitles);
            Files.deleteIfExists(NarrationCache.receipt(subtitles));
            Files.deleteIfExists(Path.of(assets.getCaptionsDir(), story.getRedditId() + ".json"));
        }
    }
}
