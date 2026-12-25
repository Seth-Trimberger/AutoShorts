package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.service.StudioOptions;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;

@Service
public record LocalBackgroundService(StudioOptions options) implements BackgroundAssetService {
    public Path selectBackground() throws IOException {
        var files = options.randomBackgrounds();
        if (files.isEmpty()) throw new IOException("Select a background manually or add one for random selection.");
        return options.directory().resolve(files.get(ThreadLocalRandom.current().nextInt(files.size())));
    }
}
