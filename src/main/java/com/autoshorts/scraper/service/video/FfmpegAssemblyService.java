package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.Model.Story;
import java.nio.file.Path;

public interface FfmpegAssemblyService {

    Path assembleVideo(Path background, Path audio, Path captions, Path output, Story story) throws Exception;

    default Path assembleVideo(Path background, Path audio, Path captions, Path output) throws Exception {
        return assembleVideo(background, audio, captions, output, new Story());
    }
}
