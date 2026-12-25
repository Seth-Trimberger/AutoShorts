package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.util.ProcessRunner;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class WhisperCaptionService implements CaptionService {

    private final AutoShortsProperties properties;
    private final CaptionPostProcessor captionPostProcessor;
    private final ScriptCaptionAligner scriptCaptionAligner;

    public WhisperCaptionService(AutoShortsProperties properties,
                                 CaptionPostProcessor captionPostProcessor,
                                 ScriptCaptionAligner scriptCaptionAligner) {
        this.properties = properties;
        this.captionPostProcessor = captionPostProcessor;
        this.scriptCaptionAligner = scriptCaptionAligner;
    }

    @Override
    public Path generateCaptions(String redditId, Path audioPath, String narrationScript) throws Exception {
        Path captionsDir = Path.of(properties.getAssets().getCaptionsDir());
        Files.createDirectories(captionsDir);

        Path expectedSrt = properties.getAssets().captionPath(redditId);
        String fingerprint = NarrationCache.captionFingerprint(properties, audioPath, narrationScript);
        if (NarrationCache.matches(expectedSrt, fingerprint)) return expectedSrt;

        // Whisper names its output after the input file. Isolate each run so a failed transcription
        // cannot accidentally attach a previous voice's JSON or SRT to a new recording.
        Path work = Files.createTempDirectory(captionsDir, "whisper-");
        Path staged = work.resolve(expectedSrt.getFileName());
        Path json = jsonPath(work, audioPath);
        try {
            switch (properties.getCaptions().getMode()) {
                case SCRIPT_ALIGNED -> generateScriptAlignedCaptions(audioPath, work, staged, narrationScript);
                case SENTENCE -> generateSentenceCaptions(audioPath, work, staged);
                case BLOCK -> generateBlockCaptions(audioPath, work, staged);
            }
            if (Files.size(staged) == 0) throw new IllegalStateException("No captions generated.");
            Path savedJson = captionsDir.resolve(redditId + ".json");
            if (Files.exists(json)) Files.move(json, savedJson, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            else Files.deleteIfExists(savedJson);
            return NarrationCache.store(staged, expectedSrt, fingerprint);
        } finally {
            try (var files = Files.list(work)) {
                for (Path file : files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(work);
        }
    }

    private Path generateBlockCaptions(Path audioPath, Path captionsDir, Path expectedSrt) throws Exception {
        List<String> command = List.of(
                properties.getWhisper().getCommand(),
                audioPath.toString(),
                "--model", properties.getWhisper().getModel(),
                "--output_format", "srt",
                "--output_dir", captionsDir.toString()
        );

        System.out.println("CAPTIONS: Generating block subtitles with whisper...");
        ProcessRunner.run(command, 60);

        return finalizeSrtOutput(audioPath, captionsDir, expectedSrt);
    }

    private Path generateSentenceCaptions(Path audioPath, Path captionsDir, Path expectedSrt) throws Exception {
        runWhisperJson(audioPath, captionsDir);

        Path whisperJson = jsonPath(captionsDir, audioPath);
        captionPostProcessor.writeSentenceSrt(whisperJson, expectedSrt);
        return expectedSrt;
    }

    private Path generateScriptAlignedCaptions(Path audioPath,
                                               Path captionsDir,
                                               Path expectedSrt,
                                               String narrationScript) throws Exception {
        // Giving Whisper the story as prior context can suppress the beginning of short recordings.
        runWhisperJson(audioPath, captionsDir);

        Path whisperJson = jsonPath(captionsDir, audioPath);
        List<CaptionCue> cues = scriptCaptionAligner.buildCues(whisperJson, narrationScript);
        SrtWriter.write(expectedSrt, SpeechPauses.adjust(properties.getFfmpeg().getPath(), audioPath, cues));

        System.out.println("CAPTIONS: Generated " + cues.size() + " script-aligned subtitle cues.");
        return expectedSrt;
    }

    private void runWhisperJson(Path audioPath, Path captionsDir) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(properties.getWhisper().getCommand());
        command.add(audioPath.toString());
        command.add("--model");
        command.add(properties.getWhisper().getModel());
        command.add("--word_timestamps");
        command.add("True");
        command.add("--output_format");
        command.add("json");
        command.add("--output_dir");
        command.add(captionsDir.toString());

        System.out.println("CAPTIONS: Generating word timestamps with whisper...");
        ProcessRunner.run(command, 60);

        Path whisperJson = jsonPath(captionsDir, audioPath);
        if (!Files.exists(whisperJson)) {
            throw new IllegalStateException("whisper did not produce JSON captions at " + whisperJson);
        }
    }

    private Path jsonPath(Path captionsDir, Path audioPath) {
        return captionsDir.resolve(stripExtension(audioPath.getFileName().toString()) + ".json");
    }

    private Path finalizeSrtOutput(Path audioPath, Path captionsDir, Path expectedSrt) throws Exception {
        Path whisperOutput = captionsDir.resolve(stripExtension(audioPath.getFileName().toString()) + ".srt");
        if (!Files.exists(whisperOutput)) {
            throw new IllegalStateException("whisper did not produce captions at " + whisperOutput);
        }

        if (!whisperOutput.equals(expectedSrt)) {
            Files.move(whisperOutput, expectedSrt, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        return expectedSrt;
    }

    private String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }
}
