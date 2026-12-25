package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.*;
import com.autoshorts.scraper.repository.*;
import java.time.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "autoshorts.worker.enabled", havingValue = "true", matchIfMissing = true)
public class AutomatedWorker {

    private final VideoPipelineOrchestrator renderer;
    private final QueueProcessor imports;
    private final QueueRepository queue;
    private final AutomationStateRepository state;
    private final SettingsRepository settings;
    private final RedditApi reddit;
    private volatile boolean ready;
    private Instant nextRender = Instant.MIN;
    private Instant nextImport = Instant.MIN;

    @EventListener(ApplicationReadyEvent.class)
    public void initialize() {
        renderer.recover();
        ready = true;
    }

    @Scheduled(fixedDelay = 2500)
    public void render() {
        if (!ready) return;
        renderer.retryDue();
        var config = settings.current();
        boolean scheduled = inWindow(config) && !Instant.now().isBefore(nextRender);
        if (scheduled) nextRender = Instant.now().plusSeconds(config.getIntervalMinutes() * 60L);
        renderer.process(!scheduled);
    }

    @Scheduled(fixedDelay = 5000)
    public void ingest() {
        if (!ready || !reddit.ready()) return;
        if (queue.findFirstByImmediateTrueAndStatusOrderByIdAsc(QueueItem.PENDING).isPresent()) {
            imports.process(true);
            return;
        }
        var config = settings.current();
        if (!inWindow(config) || Instant.now().isBefore(nextImport)) return;
        nextImport = Instant.now().plusSeconds(config.getIntervalMinutes() * 60L);
        LocalDate day = LocalDate.now();
        AutomationState counter = state
            .findById("reddit-scrape")
            .filter(s -> day.equals(s.getRunDate()))
            .orElseGet(() -> new AutomationState("reddit-scrape", day, 0));
        if (counter.getRunCount() >= config.getDailyImports()) return;
        if (
            queue.findFirstByStatusOrderByIdAsc(QueueItem.PENDING).isEmpty() && !config.getCommunities().isBlank()
        ) {
            String[] subs = config.getCommunities().split(", *");
            String sub = subs[
                Math.floorMod(Instant.now().getEpochSecond() / 60 / config.getIntervalMinutes(), subs.length)
            ];
            reddit
                .discover(sub)
                .stream()
                .filter(url -> !queue.existsByUrl(url))
                .limit(3)
                .forEach(url -> {
                    QueueItem item = new QueueItem();
                    item.setUrl(url);
                    queue.save(item);
                });
        }
        if (queue.findFirstByStatusOrderByIdAsc(QueueItem.PENDING).isPresent()) {
            counter.setRunCount(counter.getRunCount() + 1);
            state.save(counter);
            imports.processNextInQueue();
        }
    }

    private boolean inWindow(StudioSettings s) {
        int h = LocalTime.now().getHour();
        return s.isAutomation() && h >= s.getStartHour() && h < s.getEndHour();
    }
}
