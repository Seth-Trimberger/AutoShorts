package com.autoshorts.scraper.publishing;

import com.autoshorts.scraper.Model.*;
import com.autoshorts.scraper.repository.*;
import com.autoshorts.scraper.service.MediaFiles;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class Publisher {

    private static final int MAX_ATTEMPTS = 3;
    private final Platforms platforms;
    private final PublicationRepository publications;
    private final StoryRepository stories;
    private final MediaFiles files;
    private volatile boolean ready;

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        for (var p : publications.findByStatus("SENDING")) uncertain(p, "Studio stopped during transfer");
        for (var p : publications.findByStatus("IG_TESTING")) {
            p.setStatus("IG_TEST_FAILED");
            p.setMessage("Studio stopped during the upload test. Nothing was published.");
            publications.save(p);
        }
        ready = true;
    }

    public synchronized Publication schedule(Publication p, boolean approved, String version) {
        // A client using the original endpoint may only approve a single remaining destination.
        return scheduleAll(p.getStoryId(), version, approved, p.getScheduledAt(), List.of(p)).get(0);
    }

    public synchronized List<Publication> scheduleAll(
        Long storyId, String version, boolean approved, Instant scheduledAt, List<Publication> posts
    ) {
        if (!approved || storyId == null || posts == null || posts.isEmpty()) {
            throw new IllegalArgumentException("Review and approve all destinations before publishing.");
        }
        Story story = stories.findById(storyId).orElseThrow();
        if (story.getAssetStatus() != AssetStatus.COMPLETE || !Objects.equals(version, story.getVideoPath())) {
            throw new IllegalArgumentException("Video changed. Preview and approve the new version.");
        }
        files.video(story, 1);
        var enabled = platforms.connections();
        var remaining = new HashSet<String>();
        enabled.forEach((platform, connected) -> {
            if (connected) remaining.add(platform);
        });
        for (Publication prior : publications.findByStoryIdAndStatusNot(storyId, "CLOSED")) {
            if (!prior.completedOnEarlierVersion(version)) remaining.remove(prior.getPlatform());
        }
        Instant sendAt = scheduledAt == null ? Instant.now() : scheduledAt;
        for (Publication p : posts) {
            if (p == null || p.getPlatform() == null || !enabled.getOrDefault(p.getPlatform(), false)
                || (p.getStoryId() != null && !storyId.equals(p.getStoryId())) || p.getPart() != 1) {
                throw new IllegalArgumentException("Review the connected destinations and full video again.");
            }
            if (!remaining.remove(p.getPlatform())) {
                throw new DataIntegrityViolationException("This destination is already tracked.");
            }
            if (!Objects.equals(p.getAccountLabel(), platforms.accountLabel(p.getPlatform()))) {
                throw new IllegalArgumentException("The connected account changed. Review the destinations again.");
            }
            if (p.getTitle() == null || p.getTitle().isBlank() || p.getTitle().length() > 100 ||
                p.getCaption() == null || p.getCaption().length() > 2200 ||
                ("YouTube".equals(p.getPlatform()) && (p.getKids() == null ||
                    !Arrays.asList("private", "unlisted", "public").contains(p.getPrivacy()))) ||
                ("TikTok".equals(p.getPlatform()) && (p.getPrivacy() == null || p.getPrivacy().isBlank()
                    || p.getCreator() == null || p.getCreator().isBlank()))) {
                throw new IllegalArgumentException("Review title, caption, audience and visibility for " + p.getPlatform() + ".");
            }
            p.setStoryId(storyId);
            p.setCaption(story.creditedCaption(p.getCaption()));
            p.setVersion(version);
            p.setDedupe(key(p));
            p.setId(null);
            p.setApprovedAccount(platforms.accountId(p.getPlatform()));
            p.setAttempts(0);
            p.setRetryAt(null);
            p.setStatus("SCHEDULED");
            p.setRemoteId(null);
            p.setInstagramDraft(null);
            p.setDraftReadyAt(null);
            p.setMessage(null);
            p.setScheduledAt(sendAt);
        }
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException("The destination list changed. Review and approve all connected accounts.");
        }
        // The repository saves the entire batch in one transaction. Never expose half a batch to the worker.
        return publications.saveAllAndFlush(posts);
    }

    public synchronized Publication manual(Publication input, String version) {
        if (
            input == null ||
            input.getStoryId() == null ||
            !Arrays.asList("Instagram", "TikTok", "YouTube").contains(input.getPlatform()) ||
            input.getTitle() == null ||
            input.getTitle().isBlank() ||
            input.getTitle().length() > 100 ||
            input.getCaption() == null ||
            input.getCaption().length() > 2200
        ) throw new IllegalArgumentException("Choose a destination and review the title and caption.");
        var s = stories.findById(input.getStoryId()).orElseThrow();
        if (
            s.getAssetStatus() != AssetStatus.COMPLETE || !Objects.equals(version, s.getVideoPath())
        ) throw new IllegalArgumentException("Video changed. Reopen the current version.");
        files.video(s, input.getPart());
        boolean planned = input.getScheduledAt() != null;
        if (planned && !input.getScheduledAt().isAfter(Instant.now())) throw new IllegalArgumentException(
            "Pick a future time for the reminder."
        );
        Publication p = new Publication();
        p.setStoryId(s.getId());
        p.setPart(input.getPart());
        p.setVersion(version);
        p.setPlatform(input.getPlatform());
        p.setTitle(input.getTitle());
        p.setCaption(s.creditedCaption(input.getCaption()));
        if (publications.findByStoryIdAndStatusNot(p.getStoryId(), "CLOSED").stream()
            .anyMatch(prior -> prior.getPlatform().equals(p.getPlatform()) && !prior.completedOnEarlierVersion(version))) {
            throw new DataIntegrityViolationException("Video is already tracked on this destination.");
        }
        p.setDedupe(key(p));
        p.setScheduledAt(planned ? input.getScheduledAt() : Instant.now());
        p.setStatus(planned ? "MANUAL_PLAN" : "POSTED_MANUALLY");
        return publications.saveAndFlush(p);
    }

    private static String key(Publication post) {
        return post.getStoryId() + "-" + post.getPart() + "-" + post.getPlatform() + "-" + post.getVersion();
    }

    public synchronized Publication posted(Long id) {
        Publication p = publications.findById(id).orElseThrow();
        if (!"MANUAL_PLAN".equals(p.getStatus())) throw new IllegalArgumentException(
            "This item is no longer planned."
        );
        files.video(stories.findById(p.getStoryId()).orElseThrow(), p.getPart());
        p.setStatus("POSTED_MANUALLY");
        p.setScheduledAt(Instant.now());
        return publications.save(p);
    }

    public synchronized void cancel(Long id) {
        Publication p = publications.findById(id).orElseThrow();
        if (
            !Set.of("SCHEDULED", "CHECK_ACCOUNT", "FAILED", "MANUAL_PLAN", "POSTED_MANUALLY", "IG_READY", "IG_TEST_FAILED").contains(p.getStatus())
        ) throw new IllegalArgumentException("This transfer cannot be cancelled.");
        p.setStatus("CLOSED");
        p.setInstagramDraft(null);
        p.setDraftReadyAt(null);
        p.setRetryAt(null);
        p.setDedupe(null);
        publications.save(p);
    }

    private java.nio.file.Path checkedInstagramFile(Publication p) {
        if (!"Instagram".equals(p.getPlatform()) || !Boolean.TRUE.equals(platforms.connections().get("Instagram"))
            || p.getApprovedAccount() == null || !p.getApprovedAccount().equals(platforms.accountId("Instagram"))) {
            throw new IllegalArgumentException("Connect the original Instagram account first.");
        }
        Story story = stories.findById(p.getStoryId()).orElseThrow();
        if (story.getAssetStatus() != AssetStatus.COMPLETE || !Objects.equals(story.getVideoPath(), p.getVersion()))
            throw new IllegalArgumentException("This video changed. Review the current version in Library.");
        return files.video(story, p.getPart());
    }

    public synchronized Publication testInstagram(Long id, boolean hosted) {
        if (hosted && !platforms.temporaryReelLinkEnabled())
            throw new IllegalArgumentException("Temporary links are disabled.");
        Publication p = publications.findById(id).orElseThrow();
        if (!p.isInstagramTestable() || !ready || uploads.isShutdown() ||
            publications.existsByPlatformAndStatusIn("Instagram", List.of("IG_TESTING", "SENDING")))
            throw new IllegalArgumentException("This Instagram upload is not available to test.");
        var file = checkedInstagramFile(p);
        p.setStatus("IG_TESTING");
        p.setMessage(hosted
            ? "Testing via a temporary Cloudflare link. Anyone with the link can fetch the video for up to eight minutes. No post will be made."
            : "Preparing and uploading a private test copy directly to Meta. No public post will be made.");
        publications.saveAndFlush(p);
        uploads.execute(() -> {
            try {
                String draft = platforms.testReel(p, file, hosted);
                p.setInstagramDraft(draft);
                p.setDraftReadyAt(Instant.now());
                p.setStatus("IG_READY");
                p.setMessage("Instagram finished processing this video. It has not been published.");
            } catch (Exception e) {
                p.setStatus("IG_TEST_FAILED");
                String reason = e instanceof Platforms.ProviderFailure ? e.getMessage() : "Instagram upload test failed";
                p.setMessage(reason + ". Nothing was published.");
            }
            publications.save(p);
        });
        return p;
    }

    public synchronized Publication approveInstagramDraft(Long id, boolean approved, Instant testedAt) {
        Publication p = publications.findById(id).orElseThrow();
        if (!approved || !"IG_READY".equals(p.getStatus()) || p.getInstagramDraft() == null ||
            p.getDraftReadyAt() == null || !p.getDraftReadyAt().equals(testedAt) ||
            p.getDraftReadyAt().isBefore(Instant.now().minusSeconds(23 * 3600))) {
            throw new IllegalArgumentException("Review a current, processed Instagram draft first.");
        }
        checkedInstagramFile(p);
        p.setScheduledAt(Instant.now());
        p.setStatus("SCHEDULED");
        p.setAttempts(0);
        p.setRetryAt(null);
        p.setMessage(null);
        return publications.saveAndFlush(p);
    }

    // A slow upload or a Reel processing poll must not delay other destinations.
    // SENDING is persisted before dispatch and also limits each provider to one active upload.
    private final ExecutorService uploads = Executors.newFixedThreadPool(3);

    @PreDestroy
    void stop() {
        uploads.shutdownNow();
    }

    @Scheduled(fixedDelay = 5000)
    public synchronized void run() {
        if (!ready || uploads.isShutdown()) return;
        Instant now = Instant.now();
        platforms.connections().forEach((platform, enabled) -> {
            if (!enabled || publications.existsByPlatformAndStatusIn(platform, List.of("SENDING", "IG_TESTING"))) return;
            publications.due(platform, now, PageRequest.of(0, 1)).stream().findFirst().ifPresent(p -> {
                p.setAttempts(p.getAttempts() == null ? 1 : p.getAttempts() + 1);
                p.setRetryAt(null);
                p.setMessage(null);
                p.setStatus("SENDING");
                publications.saveAndFlush(p);
                uploads.execute(() -> transfer(p));
            });
        });
    }

    private void transfer(Publication p) {
        try {
            Story s = stories.findById(p.getStoryId()).orElseThrow();
            if (!p.getVersion().equals(s.getVideoPath()) || s.getAssetStatus() != AssetStatus.COMPLETE) {
                uncertain(p, "The approved video changed");
                return;
            }
            if (p.getApprovedAccount() != null && !p.getApprovedAccount().equals(platforms.accountId(p.getPlatform()))) {
                uncertain(p, "The connected account changed");
                return;
            }
            if ("Instagram".equals(p.getPlatform()) && p.getInstagramDraft() != null) {
                checkedInstagramFile(p);
                p.setRemoteId(platforms.publishReel(p.getInstagramDraft()));
                p.setInstagramDraft(null);
            } else {
                p.setRemoteId(platforms.upload(p, files.video(s, p.getPart())));
            }
        } catch (Platforms.ProviderFailure failure) {
            if (!failure.retryable()) {
                if (failure.beforePublish()) {
                    p.setStatus("FAILED");
                    p.setMessage(failure.getMessage() + ". Nothing was published.");
                    publications.save(p);
                    return;
                }
                uncertain(p, failure.getMessage());
                return;
            }
            // Keep the original approval, schedule, metadata and dedupe key on one row.
            if (p.getAttempts() < MAX_ATTEMPTS) {
                long delay = Math.max(60L * p.getAttempts(), failure.retryAfterSeconds());
                p.setRetryAt(Instant.now().plusSeconds(delay));
                p.setStatus("SCHEDULED");
                p.setMessage(failure.getMessage());
            } else {
                p.setStatus("FAILED");
                p.setMessage(failure.getMessage() + ". Automatic retries finished. Review this destination before trying again.");
            }
            publications.save(p);
            return;
        } catch (Exception e) {
            uncertain(p, "Transfer not confirmed");
            return;
        }
        p.setStatus("SUBMITTED");
        publications.save(p);
    }

    private void uncertain(Publication p, String reason) {
        p.setStatus("CHECK_ACCOUNT");
        p.setMessage(reason + ". Check the destination before clearing and resubmitting.");
        publications.save(p);
    }
}
