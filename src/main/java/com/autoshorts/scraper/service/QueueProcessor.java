package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.QueueItem;
import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.repository.QueueRepository;
import com.autoshorts.scraper.repository.StoryRepository;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class QueueProcessor {

    private static final int MAX_ATTEMPTS = 3;

    private final QueueRepository queueRepository;
    private final RedditService redditService;
    private final StoryRepository storyRepository;
    private final StoryArchive storyArchive;
    private final StoryProcessor storyProcessor;

    public QueueProcessor(
        QueueRepository queueRepository,
        RedditService redditService,
        StoryRepository storyRepository,
        StoryProcessor storyProcessor,
        StoryArchive storyArchive
    ) {
        this.queueRepository = queueRepository;
        this.redditService = redditService;
        this.storyRepository = storyRepository;
        this.storyProcessor = storyProcessor;
        this.storyArchive = storyArchive;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
        new com.fasterxml.jackson.databind.ObjectMapper();

    public synchronized void processNextInQueue() {
        process(false);
    }

    public synchronized void process(boolean immediate) {
        Optional<QueueItem> nextItem = immediate
            ? queueRepository.findFirstByImmediateTrueAndStatusOrderByIdAsc(QueueItem.PENDING)
            : queueRepository.findFirstByStatusOrderByIdAsc(QueueItem.PENDING);

        if (nextItem.isPresent()) {
            QueueItem item = nextItem.get();
            System.out.println("Processing from Queue: " + item.getUrl());

            try {
                Story scraped = redditService.scrapeStoryFromUrl(item.getUrl());
                if (scraped == null) {
                    throw new IllegalStateException("Reddit story could not be scraped");
                }

                if (storyRepository.existsByRedditId(scraped.getRedditId())) {
                    System.out.println("DATABASE: Story already exists; marking URL processed.");
                    markProcessed(item);
                    return;
                }

                String cleanContent = storyProcessor.processForScript(scraped.getTitle(), scraped.getContent());
                if (storyProcessor.meetsMinimumLength(scraped.getTitle(), cleanContent)) {
                    scraped.setContent(cleanContent);
                    scraped.setImmediate(item.getImmediate());
                    if (item.getOptionsJson() != null) scraped.configure(
                        JSON.readValue(item.getOptionsJson(), com.autoshorts.scraper.Model.StudioSettings.class)
                    );
                    StoryArchive.SaveResult saved = storyArchive.saveIfNew(scraped);
                    System.out.println(
                        saved.created()
                            ? "DATABASE: Story archived successfully."
                            : "DATABASE: Story already exists as #" + saved.story().getId() + "."
                    );
                } else {
                    item.setStatus(QueueItem.SKIPPED);
                    item.setErrorMessage("Below the 45-second minimum for URL imports.");
                    queueRepository.save(item);
                    return;
                }

                markProcessed(item);
            } catch (Exception e) {
                markFailedOrRetry(item, e);
            }
        }
    }

    private void markProcessed(QueueItem item) {
        item.setStatus(QueueItem.PROCESSED);
        item.setErrorMessage(null);
        queueRepository.save(item);
    }

    private void markFailedOrRetry(QueueItem item, Exception exception) {
        int attempts = item.getAttempts() + 1;
        item.setAttempts(attempts);
        item.setImmediate(false);
        item.setErrorMessage(messageFor(exception));
        item.setStatus(attempts >= MAX_ATTEMPTS ? QueueItem.FAILED : QueueItem.PENDING);
        queueRepository.save(item);
        System.err.println(
            "QUEUE: Attempt " +
                attempts +
                "/" +
                MAX_ATTEMPTS +
                " failed for " +
                item.getUrl() +
                ": " +
                item.getErrorMessage()
        );
    }

    private String messageFor(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }
}
