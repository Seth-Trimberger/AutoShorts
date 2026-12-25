package com.autoshorts.scraper;

import com.autoshorts.scraper.Model.AssetStatus;
import com.autoshorts.scraper.Model.QueueItem;
import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.repository.QueueRepository;
import com.autoshorts.scraper.service.PastedRedditPostParser;
import com.autoshorts.scraper.service.QueueProcessor;
import com.autoshorts.scraper.service.RedditApi;
import com.autoshorts.scraper.service.StoryArchive;
import com.autoshorts.scraper.service.StoryProcessor;
import com.autoshorts.scraper.service.VideoPipelineOrchestrator;
import com.autoshorts.scraper.service.video.VoiceResolver;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@SpringBootApplication
@EnableScheduling
@EnableAsync
public class ScraperApplication implements CommandLineRunner {

    private final QueueRepository queueRepository;
    private final QueueProcessor queueProcessor;
    private final RedditApi reddit;
    private final StoryProcessor storyProcessor;
    private final StoryArchive storyArchive;
    private final VideoPipelineOrchestrator videoPipelineOrchestrator;
    private final AutoShortsProperties properties;
    private final VoiceResolver voices;

    public ScraperApplication(QueueRepository queueRepository,
                              QueueProcessor queueProcessor,
                              RedditApi reddit,
                              StoryProcessor storyProcessor,
                              StoryArchive storyArchive,
                              VideoPipelineOrchestrator videoPipelineOrchestrator,
                              AutoShortsProperties properties, VoiceResolver voices) {
        this.voices = voices;
        this.queueRepository = queueRepository;
        this.queueProcessor = queueProcessor;
        this.reddit = reddit;
        this.storyProcessor = storyProcessor;
        this.storyArchive = storyArchive;
        this.videoPipelineOrchestrator = videoPipelineOrchestrator;
        this.properties = properties;
    }

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("preview-paste")) {
            previewPaste();
            return;
        }
        SpringApplication.run(ScraperApplication.class, args);
    }

    private static void previewPaste() {
        if (System.console() != null) {
            System.err.println("Paste the full Reddit page text, then press Enter and Ctrl+D to preview.");
        }
        try {
            String pasted = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            PastedRedditPostParser.ParsedPost post = PastedRedditPostParser.parse(pasted);
            System.out.println(post.title());
            System.out.println();
            System.out.println(post.body());
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("Could not preview the Reddit paste: " + e.getMessage());
            System.exit(1);
        }
    }

    @Override
    public void run(String... args) {
        if (!properties.getCli().isEnabled()) {
            System.out.println("CLI disabled (autoshorts.cli.enabled=false). Scheduling and automation continue.");
            return;
        }

        if (System.console() == null) {
            System.out.println("No interactive console detected. CLI skipped; scheduling and automation continue.");
            return;
        }

        boolean exitRequested;
        try (Terminal terminal = TerminalBuilder.builder().system(true).dumb(false).build()) {
            LineReader reader = LineReaderBuilder.builder().terminal(terminal)
                    .parser(new DefaultParser().escapeChars(null))
                    .option(LineReader.Option.BRACKETED_PASTE, true)
                    .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
                    .variable(LineReader.DISABLE_HISTORY, true)
                    .build();
            exitRequested = runConsole(reader);
        } catch (IOException | IllegalStateException e) {
            System.err.println("Could not open the interactive terminal: " + e.getMessage());
            return;
        }
        if (exitRequested) {
            System.out.println("Exiting application...");
            System.exit(0);
        }
        System.out.println("stdin closed. CLI exiting; scheduling and automation continue.");
    }

    private boolean runConsole(LineReader reader) {
        System.out.println("\n--- AutoShorts ---");
        System.out.println("Paste a Reddit page or a title and story, then press Enter to save and render.");
        if (reddit.ready()) System.out.println("Enter a Reddit URL to queue it or 'process' to import one.");
        System.out.println("Commands: 'render' for the next pending story,");
        System.out.println("          'render <id>' for specific story, 'render <id> voice <voice>' to override voice,");
        System.out.println("          'voices' to list default voice pool, 'exit' to quit.");

        while (true) {
            String input;
            try {
                input = reader.readLine("> ").strip();
            } catch (UserInterruptException e) {
                continue;
            } catch (EndOfFileException e) {
                return false;
            }

            if (input.contains("\n")) {
                saveAndRenderPaste(input);
                continue;
            }

            if (input.equalsIgnoreCase("exit")) {
                return true;
            }

            if (!reddit.ready() && (input.equalsIgnoreCase("process") || input.startsWith("http"))) {
                System.out.println("URL imports are off. Paste the title and story text together.");
                continue;
            }
            if (input.equalsIgnoreCase("process")) {
                queueProcessor.processNextInQueue();
                continue;
            }

            if (input.equalsIgnoreCase("render")) {
                videoPipelineOrchestrator.processNextStoryForVideo();
                continue;
            }

            if (input.equalsIgnoreCase("voices")) {
                printVoicePool();
                continue;
            }

            if (input.toLowerCase().startsWith("render ")) {
                handleRenderCommand(input.substring(7).trim());
                continue;
            }

            if (input.startsWith("http")) {
                try { input = RedditApi.canonical(input); }
                catch (IllegalArgumentException e) { System.out.println(e.getMessage()); continue; }
                if (!queueRepository.existsByUrl(input)) {
                    QueueItem item = new QueueItem();
                    item.setUrl(input);
                    item.setStatus(0);
                    queueRepository.save(item);
                    System.out.println("ADDED: " + input);
                } else {
                    System.out.println("SKIPPED: URL already in queue.");
                }
            } else if (!input.isEmpty()) {
                System.out.println("Paste a full story or use 'render', 'voices', or 'exit'.");
            }
        }
    }

    private void saveAndRenderPaste(String text) {
        Story draft;
        try {
            draft = storyProcessor.preparePastedStory(text);
        } catch (IllegalArgumentException e) {
            System.out.println("Could not use the paste: " + e.getMessage());
            return;
        }

        try {
            StoryArchive.SaveResult result = storyArchive.saveIfNew(draft);
            Story story = result.story();
            System.out.println(result.created() ? "Saved story #" + story.getId() + "."
                    : "Story already saved as #" + story.getId() + ".");
            if (story.getAssetStatus() == AssetStatus.COMPLETE && story.getVideoPath()!=null && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(story.getVideoPath()))) {
                System.out.println("Video already exists: " + story.getVideoPath());
                return;
            }
            videoPipelineOrchestrator.renderStory(story.getId());
        } catch (DataAccessException e) {
            System.err.println("Could not finish processing the paste. Check the database and try again.");
        }
    }

    private void printVoicePool() {
        AutoShortsProperties.Tts tts = properties.getTts();
        System.out.println("Default: " + (voices.randomDefault() ? "random" : tts.getVoice()));
        for (var v : voices.catalog()) {
            System.out.println("  " + v.id() + " — " + v.name() + " (" + v.style() + ")" +
                (v.paid() ? " · ElevenLabs credits" : "") + (voices.available(v) ? "" : " · API key required"));
        }
        System.out.println("Override: render <id> voice <name>");
    }

    private void handleRenderCommand(String args) {
        String[] parts = args.split("\\s+");
        if (parts.length == 0 || parts[0].isBlank()) {
            System.out.println("INVALID: render id must be a number, e.g. 'render 1'.");
            return;
        }

        try {
            long storyId = Long.parseLong(parts[0]);
            String voiceOverride = null;
            if (parts.length >= 3 && parts[1].equalsIgnoreCase("voice")) {
                voiceOverride = parts[2];
            } else if (parts.length != 1) {
                System.out.println("INVALID: use 'render <id>' or 'render <id> voice <voiceName>'.");
                return;
            }

            videoPipelineOrchestrator.renderStory(storyId, voiceOverride);
        } catch (IllegalArgumentException e) {
            if (!(e instanceof NumberFormatException)) { System.out.println(e.getMessage()); return; }
            System.out.println("INVALID: render id must be a number, e.g. 'render 1'.");
        }
    }
}
