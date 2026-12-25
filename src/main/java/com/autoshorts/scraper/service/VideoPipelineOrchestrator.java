package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.*;
import com.autoshorts.scraper.repository.*;
import com.autoshorts.scraper.service.video.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VideoPipelineOrchestrator {

    private final StoryRepository stories;
    private final TtsService tts;
    private final CaptionService captions;
    private final BackgroundAssetService backgrounds;
    private final FfmpegAssemblyService assembly;
    private final VoiceResolver voices;
    private final SettingsRepository settings;
    private final StudioOptions options;
    private final MediaFiles media;
    private final ReentrantLock renderer = new ReentrantLock();
    private Long active;
    private Thread thread;
    private boolean cancelled;

    public synchronized void recover() {
        for (Story s : stories.findByAssetStatusIn(List.of(AssetStatus.RENDERING, AssetStatus.AUDIO_READY))) {
            if (s.getRequestedVoice() != null && s.getRequestedVoice().startsWith("eleven:")) {
                s.setAssetStatus(AssetStatus.FAILED);
                s.setRetryAt(null);
                s.setErrorMessage("ElevenLabs render interrupted. Check usage before rendering again.");
            } else {
                s.setAssetStatus(AssetStatus.PENDING);
                s.setImmediate(true);
            }
            stories.save(s);
        }
    }

    public void processNextStoryForVideo() {
        process(false);
    }

    public void process(boolean immediateOnly) {
        if (renderer.isLocked()) return;
        var next = immediateOnly
            ? stories.findFirstByImmediateTrueAndAssetStatusOrderByIdAsc(AssetStatus.PENDING)
            : stories.findFirstByAssetStatusOrderByIdAsc(AssetStatus.PENDING);
        next.ifPresent(s -> renderStory(s.getId(), null));
    }

    public synchronized void retryDue() {
        for (Story s : stories.findByAssetStatusAndRetryAtBefore(AssetStatus.FAILED, Instant.now())) {
            s.setAssetStatus(AssetStatus.PENDING);
            s.setRetryAt(null);
            stories.save(s);
        }
    }

    public synchronized Story enqueue(Long id, StudioSettings config) {
        Story story = editable(id);
        story.configure(options.validate(config));
        story.setAttempts(0);
        story.setRetryAt(null);
        story.setImmediate(true);
        story.setErrorMessage(null);
        story.setAssetStatus(AssetStatus.PENDING);
        return stories.save(story);
    }

    public synchronized Story editable(Long id) {
        if (id.equals(active)) throw new IllegalArgumentException(
            "Wait for the active render or cancel it first."
        );
        return stories.findById(id).orElseThrow(() -> new IllegalArgumentException("Story does not exist."));
    }

    public synchronized void cancel(Long id) {
        if (id.equals(active)) {
            cancelled = true;
            thread.interrupt();
            return;
        }
        Story s = editable(id);
        if (
            s.getAssetStatus() != AssetStatus.PENDING && s.getRetryAt() == null
        ) throw new IllegalArgumentException("No job to cancel.");
        s.setAssetStatus(AssetStatus.CANCELLED);
        s.setRetryAt(null);
        stories.save(s);
    }

    public void renderStory(Long id) {
        renderStory(id, null);
    }

    public void renderStory(Long id, String voice) {
        renderer.lock();
        try {
            Story s;
            synchronized (this) {
                s = editable(id);
                if (s.getAssetStatus() == AssetStatus.COMPLETE && !media.available(s)) s = enqueue(
                    id,
                    settings.current()
                );
                if (
                    stories.claimForRendering(
                        id,
                        AssetStatus.RENDERING,
                        AssetStatus.PENDING,
                        AssetStatus.FAILED
                    ) == 0
                ) {
                    System.out.println("Story is complete, cancelled or already rendering.");
                    return;
                }
                active = id;
                thread = Thread.currentThread();
                cancelled = false;
            }
            render(s, voice);
        } finally {
            synchronized (this) {
                active = null;
                thread = null;
                Thread.interrupted();
            }
            renderer.unlock();
        }
    }

    private void render(Story s, String voice) {
        int attempts = (s.getAttempts() == null ? 0 : s.getAttempts()) + 1;
        s.setAttempts(attempts);
        s.setRetryAt(null);
        s.setErrorMessage(null);
        s.setAssetStatus(AssetStatus.RENDERING);
        boolean paid = false;
        try {
            if (s.getRequestedVoice() == null) s.configure(settings.current());
            String selected = voices.resolveVoice(voice == null ? s.getRequestedVoice() : voice);
            paid = selected.startsWith("eleven:");
            // Retries must keep the resolved narrator even if it was randomly selected.
            s.setRequestedVoice(selected);
            stories.save(s);
            String key = s.getRedditId();
            if (!key.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid story ID");
            String script = NarrationScript.build(s.getTitle(), s.getContent());
            if (
                !s.getBackground().isEmpty() && !options.backgrounds().contains(s.getBackground())
            ) throw new IllegalArgumentException("Selected background is missing.");
            Path bg = s.getBackground().isBlank()
                ? backgrounds.selectBackground()
                : options.directory().resolve(s.getBackground());
            Path audio = tts.synthesize(key, script, selected);
            checkCancelled();
            s.setAudioPath(audio.toString());
            s.setAssetStatus(AssetStatus.AUDIO_READY);
            stories.save(s);
            Path subs = captions.generateCaptions(key, audio, script);
            checkCancelled();
            if (Files.size(subs) == 0) throw new IllegalStateException("No captions generated.");
            Path output = media.output();
            assembly.assembleVideo(bg, audio, subs, output, s);
            synchronized (this) {
                checkCancelled();
                s.setVideoPath(output.toString());
                s.setTtsVoice(selected);
                String renderedBackground = bg.getFileName().toString();
                var attribution = StudioOptions.ATTRIBUTIONS.get(renderedBackground);
                s.setRenderedBackground(renderedBackground);
                s.setBackgroundCredit(attribution == null ? null : attribution.credit());
                s.setParts(1);
                s.setAssetStatus(AssetStatus.COMPLETE);
                stories.save(s);
                System.out.println("VIDEO COMPLETE: " + output);
                active = null;
            }
        } catch (Exception e) {
            synchronized (this) {
                Thread.interrupted();
                s.setAssetStatus(cancelled ? AssetStatus.CANCELLED : AssetStatus.FAILED);
                if (!cancelled) {
                    String reason = e.getMessage();
                    if (reason == null || reason.startsWith("Command ")) reason =
                        "External tool failed during " +
                        (s.getAudioPath() == null ? "narration" : "audio or video processing") +
                        ". Check network, Whisper and FFmpeg with subtitle support.";
                    s.setErrorMessage(reason);
                    if (!paid && attempts < 3) s.setRetryAt(Instant.now().plusSeconds(60L * attempts));
                    System.err.println("Render failed for #" + s.getId() + ": " + reason);
                }
                stories.save(s);
                active = null;
            }
        }
    }

    private synchronized void checkCancelled() throws InterruptedException {
        if (cancelled) throw new InterruptedException();
    }
}
