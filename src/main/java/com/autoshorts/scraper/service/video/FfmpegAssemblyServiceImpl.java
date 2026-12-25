package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.config.BackgroundMode;
import com.autoshorts.scraper.util.ProcessRunner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class FfmpegAssemblyServiceImpl implements FfmpegAssemblyService {

    private final AutoShortsProperties properties;

    public FfmpegAssemblyServiceImpl(AutoShortsProperties properties) {
        this.properties = properties;
    }

    @Override
    public Path assembleVideo(
        Path backgroundVideo,
        Path audioPath,
        Path captionPath,
        Path outputPath,
        Story story
    ) throws Exception {
        Files.createDirectories(outputPath.getParent());

        int width = properties.getVideo().getWidth();
        int height = properties.getVideo().getHeight();
        String subtitleFilter = buildSubtitleFilter(captionPath, story);

        List<String> command = new ArrayList<>();
        command.add(properties.getFfmpeg().getPath());
        command.add("-stream_loop");
        command.add("-1");
        command.add("-i");
        command.add(backgroundVideo.toString());
        command.add("-i");
        command.add(audioPath.toString());

        if (
            story.getCrop() == null
                ? properties.getVideo().getBackgroundMode() == BackgroundMode.BLUR_FILL
                : !story.getCrop()
        ) {
            command.add("-filter_complex");
            command.add(buildBlurFillFilter(width, height, subtitleFilter));
            command.add("-map");
            command.add("[vout]");
        } else {
            String videoFilter = buildCropFilter(width, height) + subtitleFilter;
            command.add("-vf");
            command.add(videoFilter);
            command.add("-map");
            command.add("0:v");
        }

        command.add("-map");
        command.add("1:a");
        command.add("-c:v");
        command.add("libx264");
        command.add("-preset");
        command.add("fast");
        command.add("-crf");
        command.add("23");
        command.add("-c:a");
        command.add("aac");
        command.add("-b:a");
        command.add("192k");
        double duration = MediaProbe.seconds(properties.getFfmpeg().getPath(), audioPath);
        command.addAll(List.of("-t", Double.toString(duration), "-shortest"));
        command.add("-y");
        command.addAll(List.of("-pix_fmt", "yuv420p", "-ar", "48000"));
        command.addAll(List.of("-movflags", "+faststart", outputPath.toString()));

        System.out.println("FFMPEG: Assembling " + width + "x" + height + " video...");
        ProcessRunner.run(command, 30);

        if (!Files.exists(outputPath) || Files.size(outputPath) == 0) {
            throw new IllegalStateException("ffmpeg did not produce video at " + outputPath);
        }

        double rendered = MediaProbe.seconds(properties.getFfmpeg().getPath(), outputPath);
        if (rendered + 0.1 < duration) throw new IllegalStateException(
            "Video ended before the narration finished."
        );
        return outputPath;
    }

    private String buildCropFilter(int width, int height) {
        return (
            "scale=" + width + ":" + height + ":force_original_aspect_ratio=increase,crop=" + width + ":" + height
        );
    }

    private String buildBlurFillFilter(int width, int height, String subtitleFilter) {
        int blur = properties.getVideo().getBlurStrength();
        String compose =
            "[0:v]split=2[bg][fg];" +
            "[bg]scale=" +
            width +
            ":" +
            height +
            ":force_original_aspect_ratio=increase,crop=" +
            width +
            ":" +
            height +
            ",boxblur=" +
            blur +
            ":1[blurred];" +
            "[fg]scale=" +
            width +
            ":" +
            height +
            ":force_original_aspect_ratio=decrease[sharp];" +
            "[blurred][sharp]overlay=(W-w)/2:(H-h)/2";

        if (subtitleFilter.isEmpty()) {
            return compose + "[vout]";
        }

        return compose + subtitleFilter + "[vout]";
    }

    private String buildSubtitleFilter(Path captionPath, Story story) {
        if (captionPath == null || !Files.exists(captionPath)) {
            return "";
        }

        String subtitlePath = escapeFilterPath(toFilterRelativePath(captionPath).toString());
        AutoShortsProperties.Video video = properties.getVideo();
        String color = "gold".equals(story.getColor())
            ? "50DAFF"
            : "mint".equals(story.getColor())
              ? "BDFF80"
              : "FFFFFF";
        int size = story.getFontSize() == null ? video.getCaptionFontSize() : story.getFontSize();
        int margin = story.getMargin() == null ? video.getCaptionMarginV() : story.getMargin();
        // SRT's default libass canvas is 288 units high. Match the editor's width-based scale.
        int captionSize = Math.max(1, Math.round((size * (float) video.getWidth()) / video.getHeight()));
        int outline = Math.max(
            1,
            Math.round((video.getCaptionOutline() * (float) video.getWidth()) / video.getHeight())
        );
        String forceStyle = escapeFilterOption(
            "FontName=Arial,Bold=1,FontSize=" +
                captionSize +
                ",PrimaryColour=&H" +
                color +
                "&," +
                "OutlineColour=&H000000&,BackColour=&H00000000&,BorderStyle=" +
                video.getCaptionBorderStyle() +
                ",Outline=" +
                outline +
                ",Shadow=0,Alignment=2,MarginV=" +
                margin
        );

        return ",subtitles=" + subtitlePath + ":force_style=" + forceStyle;
    }

    private Path toFilterRelativePath(Path captionPath) {
        Path absolute = captionPath.toAbsolutePath().normalize();
        Path workingDir = Path.of("").toAbsolutePath().normalize();
        if (absolute.startsWith(workingDir)) {
            return workingDir.relativize(absolute);
        }
        return absolute;
    }

    private String escapeFilterPath(String path) {
        return path.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'").replace(",", "\\,");
    }

    private String escapeFilterOption(String value) {
        return value
            .replace("\\", "\\\\")
            .replace(":", "\\:")
            .replace("'", "\\'")
            .replace(",", "\\,")
            .replace("&", "\\&");
    }
}
