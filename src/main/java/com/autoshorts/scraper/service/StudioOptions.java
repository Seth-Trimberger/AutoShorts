package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.StudioSettings;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.service.video.VoiceResolver;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public record StudioOptions(AutoShortsProperties properties, VoiceResolver voices) {
    public record Attribution(String credit, String review) {
        public boolean automatic() {
            return review == null;
        }
    }

    // Use the actual file selected by the renderer, never a draft's requested background.
    public static final Map<String, Attribution> ATTRIBUTIONS = Map.of(
        "Minecraft Parkour.mp4",
        new Attribution(
            "Minecraft parkour footage via Internet Archive — https://archive.org/details/minecraft-parkour-gameplay-no-copyright-4-k",
            "The archive lists no recorder or license. Verify reuse rights before publishing. Manual selection only."
        ),
        "Subway Surfers.mp4",
        new Attribution(
            "Subway Surfers Classic gameplay by SYBO — https://www.youtube.com/watch?v=QPW3XwBoQlw",
            null
        )
    );

    public List<String> randomBackgrounds() {
        return backgrounds().stream()
            .filter(name -> !ATTRIBUTIONS.containsKey(name) || ATTRIBUTIONS.get(name).automatic())
            .toList();
    }

    public Path directory() {
        return Path.of(properties.getAssets().getBackgroundsDir());
    }

    public List<String> backgrounds() {
        try (var stream = Files.list(directory())) {
            return stream
                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                .map(p -> p.getFileName().toString())
                .filter(s -> !s.equalsIgnoreCase("test_video.mp4"))
                .filter(s -> s.matches("(?i).+\\.(mov|webm|mp4)"))
                .sorted()
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    public StudioSettings validate(StudioSettings s) {
        if (
            s == null ||
            s.getVoice() == null ||
            s.getBackground() == null ||
            s.getCommunities() == null ||
            (!s.getBackground().isEmpty() && !backgrounds().contains(s.getBackground())) ||
            s.getStartHour() < 0 ||
            s.getStartHour() >= s.getEndHour() ||
            s.getEndHour() > 24 ||
            s.getDailyImports() < 1 ||
            s.getDailyImports() > 100 ||
            s.getIntervalMinutes() < 1 ||
            s.getIntervalMinutes() > 1440 ||
            s.getFontSize() < 12 ||
            s.getFontSize() > 48 ||
            s.getMargin() < 10 ||
            s.getMargin() > 200 ||
            !List.of("white", "gold", "mint").contains(s.getColor()) ||
            !s.getCommunities().matches("([A-Za-z0-9_]{2,21}(, *[A-Za-z0-9_]{2,21}){0,8})?")
        ) throw new IllegalArgumentException("Check the selected media, schedule and caption settings.");
        if (!s.getVoice().isEmpty() && !s.getVoice().equals("random")) voices.require(s.getVoice());
        s.setId(1L);
        return s;
    }
}
