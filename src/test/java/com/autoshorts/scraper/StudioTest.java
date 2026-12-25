package com.autoshorts.scraper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.autoshorts.scraper.Model.*;
import com.autoshorts.scraper.config.ExternalToolValidator;
import com.autoshorts.scraper.publishing.Platforms;
import com.autoshorts.scraper.repository.*;
import com.autoshorts.scraper.service.*;
import com.autoshorts.scraper.service.video.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.Map;
import java.util.List;
import java.time.Instant;
import com.autoshorts.scraper.publishing.Publisher;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
        "spring.datasource.url=jdbc:h2:mem:studio;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.sql.init.mode=never",
        "autoshorts.cli.enabled=false",
        "autoshorts.worker.enabled=false",
        "REDDIT_IMPORTS_ENABLED=false",
        "REDDIT_TOKEN=unused-test-token",
        "REDDIT_USER_AGENT=AutoShortsTest",
        "STUDIO_PASSWORD=",
        "autoshorts.tts.elevenlabs-key=",
        "server.address=127.0.0.1",
        "autoshorts.assets.output-dir=target/test-media",
        "autoshorts.assets.audio-dir=target/test-audio",
        "autoshorts.assets.captions-dir=target/test-subs",
        "autoshorts.assets.backgrounds-dir=target/test-backgrounds",
    }
)
@AutoConfigureMockMvc
class StudioTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    StoryRepository stories;

    @Autowired
    PublicationRepository posts;

    @Autowired
    VideoPipelineOrchestrator renderer;

    @Autowired
    MediaFiles media;

    @Autowired
    StudioOptions options;

    @Autowired
    ObjectMapper json;

    @MockitoBean
    TtsService tts;

    @MockitoBean
    CaptionService captions;

    @MockitoBean
    BackgroundAssetService backgrounds;

    @MockitoBean
    FfmpegAssemblyService encoder;

    @MockitoBean
    Platforms platforms;

    @MockitoBean
    ExternalToolValidator validator;

    @BeforeEach
    void clear() {
        posts.deleteAll();
        stories.deleteAll();
        when(platforms.connections()).thenReturn(Map.of("YouTube", true));
    }

    private Story submit() throws Exception {
        var request = post("/api/stories")
            .header("X-AutoShorts", "1")
            .contentType("application/json")
            .content("{\"text\":\"A story\\nThe first line of the story.\"}");
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.assetStatus").value("PENDING"));
        return stories.findAll().get(0);
    }

    @Test
    void previewRequiresListedVoiceAndCachesOneSample() throws Exception {
        String id = "en-US-AndrewMultilingualNeural";
        mvc.perform(get("/api/status"))
            .andExpect(jsonPath("$.defaultVoice").value(id))
            .andExpect(jsonPath("$.narrators[0].name").value("Andrew"));
        String path = "/api/voices/preview";
        mvc.perform(post(path).param("voice", id)).andExpect(status().isForbidden());
        for (String invalid : List.of("eleven:adam", "../file", "random")) {
            mvc.perform(post(path).param("voice", invalid).header("X-AutoShorts", "1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isString());
        }
        verifyNoInteractions(tts);
        Path sample = Files.createTempFile("mock-narrator", ".mp3");
        Files.writeString(sample, "audio");
        when(tts.synthesize(startsWith("preview-"), anyString(), eq(id))).thenReturn(sample);
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(path).param("voice", id).header("X-AutoShorts", "1"))
                .andExpect(status().isOk()).andExpect(content().contentType("audio/mpeg"))
                .andExpect(content().string("audio"));
        }
        verify(tts).synthesize(startsWith("preview-"), anyString(), eq(id));
        assertFalse(Files.exists(sample));
        assertEquals(0, stories.count());
    }

    @Test
    void checkingSavedNarrationDoesNotGenerateSpeechOrCaptions() throws Exception {
        var story = submit();
        String path = "/api/stories/" + story.getId() + "/narration";
        mvc.perform(get(path).param("voice", "en-US-AndrewMultilingualNeural"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.audio").value(false))
            .andExpect(jsonPath("$.captions").value(false));
        mvc.perform(get(path).param("voice", "../unknown")).andExpect(status().isBadRequest());
        verifyNoInteractions(tts, captions);
    }

    @Test
    void paidNarrationDoesNotAutomaticallySpendCreditsOnRetryOrRecovery() throws Exception {
        Story s = submit();
        Long id = s.getId();
        var config = new StudioSettings();
        config.setVoice("eleven:adam");
        assertThrows(IllegalArgumentException.class, () -> renderer.enqueue(id, config));
        when(backgrounds.selectBackground()).thenReturn(Path.of("background.mp4"));
        when(tts.synthesize(anyString(), anyString(), eq("eleven:adam")))
            .thenThrow(new java.io.IOException("No credits"));
        renderer.renderStory(s.getId(), "Adam");
        s = stories.findById(s.getId()).orElseThrow();
        assertEquals(AssetStatus.FAILED, s.getAssetStatus());
        assertNull(s.getRetryAt());
        assertEquals("eleven:adam", s.getRequestedVoice());
        s.setAssetStatus(AssetStatus.AUDIO_READY);
        stories.save(s);
        renderer.recover();
        assertEquals(AssetStatus.FAILED, stories.findById(s.getId()).orElseThrow().getAssetStatus());
    }

    @Test
    void statusAndValidation() throws Exception {
        mvc.perform(get("/api/status")).andExpect(status().isOk()).andExpect(jsonPath("$.voices").isArray());
        mvc.perform(post("/api/stories")).andExpect(status().isForbidden());
        mvc.perform(
            post("/api/stories")
                .header("X-AutoShorts", "1")
                .contentType("application/json")
                .content("{\"text\":\"no body\"}")
        ).andExpect(status().isBadRequest());
        mvc.perform(
            put("/api/settings")
                .header("X-AutoShorts", "1")
                .contentType("application/json")
                .content("{\"background\":\"../bad.mp4\"}")
        ).andExpect(status().isBadRequest());
    }

    @Test
    void manualModeAcceptsCopiedPostWithoutImportingRepliesOrFetchingUrls() throws Exception {
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.reddit").value(false));
        mvc.perform(post("/api/queue").header("X-AutoShorts", "1").contentType("application/json")
            .content("{\"url\":\"https://redd.it/abcdef\"}")).andExpect(status().isBadRequest());
        var text = """
            Skip to main content
            A long walk : r/example
            u/example
            A long walk
            I walked across town.
            Upvote
            25
            Downvote
            7
            Go to comments
            This is a reply.
            """;
        mvc.perform(post("/api/stories").header("X-AutoShorts", "1").contentType("application/json")
            .content(json.writeValueAsString(Map.of("text", text))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.title").value("A long walk"))
            .andExpect(jsonPath("$.content").value("I walked across town."))
            .andExpect(jsonPath("$.immediate").value(true));
    }

    @Test
    void pasteRenderStreamAndDelete() throws Exception {
        var id = submit().getId();
        assertEquals(id, submit().getId());
        assertEquals(1, stories.count());
        Path sub = Files.createTempFile("cue", ".srt");
        Files.writeString(sub, "test cue");
        when(backgrounds.selectBackground()).thenReturn(Path.of("Subway Surfers.mp4"));
        when(tts.synthesize(anyString(), anyString(), anyString())).thenReturn(Path.of("audio.mp3"));
        when(captions.generateCaptions(anyString(), any(), anyString())).thenReturn(sub);
        when(encoder.assembleVideo(any(), any(), any(), any(), any())).thenAnswer(call -> {
            Path dest = call.getArgument(3);
            Files.createDirectories(dest.getParent());
            Files.writeString(dest, "test-video");
            return dest;
        });
        renderer.process(true);
        var s = stories.findById(id).orElseThrow();
        assertEquals(AssetStatus.COMPLETE, s.getAssetStatus());
        assertEquals("", s.getBackground());
        assertEquals("Subway Surfers.mp4", s.getRenderedBackground());
        String credit = s.getBackgroundCredit();
        assertTrue(credit.contains("SYBO"));
        assertEquals(1, s.getParts());
        assertEquals("video.mp4", Path.of(s.getVideoPath()).getFileName().toString());
        for (String caption : new String[] { "Story", "Story\n\n" + credit }) {
            var export = Map.of(
                "storyId", id, "title", "Test",
                "caption", caption, "version", s.getVideoPath()
            );
            var task = mvc.perform(post("/api/exports").header("X-AutoShorts", "1")
                .contentType("application/json").content(json.writeValueAsString(export))).andReturn();
            var bytes = mvc.perform(asyncDispatch(task)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
            try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
                assertEquals("story-" + id + ".mp4", zip.getNextEntry().getName());
                assertEquals("title.txt", zip.getNextEntry().getName());
                assertEquals("caption.txt", zip.getNextEntry().getName());
                assertEquals("Story\n\n" + credit, new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                assertEquals("comment.txt", zip.getNextEntry().getName());
                assertEquals(credit, new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                assertNull(zip.getNextEntry());
            }
        }
        Path path = media.video(s, 1);
        mvc.perform(get("/api/videos/" + id).header("Range", "bytes=0-3"))
            .andExpect(status().isPartialContent())
            .andExpect(content().string("test"));
        mvc.perform(get("/api/videos/" + id + "?part=2")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/videos/" + id + "?part=3")).andExpect(status().isBadRequest());
        when(backgrounds.selectBackground()).thenReturn(Path.of("Blue hour.mp4"));
        renderer.enqueue(id, new StudioSettings());
        renderer.process(true);
        var updated = stories.findById(id).orElseThrow();
        assertNull(updated.getBackgroundCredit());
        Path updatedPath = media.video(updated, 1);
        Files.deleteIfExists(path);
        mvc.perform(delete("/api/stories/" + id).header("X-AutoShorts", "1")).andExpect(status().isOk());
        assertFalse(Files.exists(updatedPath));
        Files.deleteIfExists(sub);
    }

    @Test
    void reviewedGameplayIsSelectableButNeverRandom() throws Exception {
        var file = options.directory().resolve("Minecraft Parkour.mp4");
        Files.createFile(file);
        try {
            assertTrue(options.backgrounds().contains("Minecraft Parkour.mp4"));
            assertFalse(options.randomBackgrounds().contains("Minecraft Parkour.mp4"));
            Story s = new Story();
            String credit = StudioOptions.ATTRIBUTIONS.get("Minecraft Parkour.mp4").credit();
            s.setBackgroundCredit(credit);
            assertEquals(credit, s.creditedCaption(""));
            assertEquals(2200, s.creditedCaption("a".repeat(2198 - credit.length())).length());
            assertThrows(IllegalArgumentException.class, () -> s.creditedCaption("a".repeat(2200)));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void oldDurationSettingsAndSegmentRequestsCannotProducePartialExports() throws Exception {
        mvc.perform(put("/api/settings").header("X-AutoShorts", "1").contentType("application/json")
                .content("{\"partSeconds\":15}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.partSeconds").doesNotExist())
            .andExpect(jsonPath("$.legacyPartSeconds").doesNotExist());
        Story s = submit();
        Path path = media.output();
        Files.createDirectories(path.getParent());
        Files.writeString(path, "old clip");
        s.setVideoPath(path.toString());
        s.setParts(2);
        s.setAssetStatus(AssetStatus.COMPLETE);
        stories.save(s);
        mvc.perform(get("/api/videos/" + s.getId())).andExpect(status().isBadRequest());
        for (int part : new int[] { 1, 2 }) {
            if (part == 2) {
                s.setParts(1);
                stories.save(s);
            }
            var fields = Map.of("storyId", s.getId(), "title", "Old", "caption", "Old", "part", part,
                "platform", "YouTube", "kids", false, "privacy", "private", "version", path.toString());
            mvc.perform(post("/api/exports").header("X-AutoShorts", "1").contentType("application/json")
                .content(json.writeValueAsString(fields))).andExpect(status().isBadRequest());
            var approval = Map.of("post", fields, "approved", true, "version", path.toString());
            for (String endpoint : new String[] { "/api/publications", "/api/publications/manual" }) {
                mvc.perform(post(endpoint).header("X-AutoShorts", "1").contentType("application/json")
                    .content(json.writeValueAsString(approval))).andExpect(status().isBadRequest());
            }
        }
        assertEquals(0, posts.count());
        assertTrue(Files.exists(path));
        Files.delete(path);
    }

    @Test
    void interruptedJobsRetryAndCancel() throws Exception {
        Story s = submit();
        s.setAssetStatus(AssetStatus.AUDIO_READY);
        stories.save(s);
        renderer.recover();
        when(backgrounds.selectBackground()).thenThrow(new java.io.IOException("No footage"));
        renderer.process(true);
        s = stories.findById(s.getId()).orElseThrow();
        assertEquals(AssetStatus.FAILED, s.getAssetStatus());
        assertNotNull(s.getRetryAt());
        renderer.cancel(s.getId());
        assertEquals(AssetStatus.CANCELLED, stories.findById(s.getId()).orElseThrow().getAssetStatus());
    }

    @Test
    void editedVideoCanBeApprovedWithoutReplacingTheEarlierPost() throws Exception {
        Story story = submit();
        Path current = media.output();
        Files.createDirectories(current.getParent());
        Files.writeString(current, "edited video");
        story.setAssetStatus(AssetStatus.COMPLETE);
        story.setVideoPath(current.toString());
        stories.save(story);
        Publication earlier = new Publication();
        earlier.setStoryId(story.getId());
        earlier.setPlatform("YouTube");
        earlier.setDedupe(story.getId() + "-1-YouTube");
        earlier.setRemoteId("original");
        earlier.setVersion("earlier/video.mp4");
        earlier.setStatus("SUBMITTED");
        posts.saveAndFlush(earlier);
        mvc.perform(get("/api/status"))
            .andExpect(jsonPath("$.publications[0].previousVersion").value(true))
            .andExpect(jsonPath("$.publications[0].version").doesNotExist());
        var fields = Map.of(
            "storyId", story.getId(), "platform", "YouTube", "privacy", "private", "kids", false,
            "title", "Revised", "caption", "Edited", "scheduledAt", "2099-01-01T00:00:00Z"
        );
        for (int i = 0; i < 4; i++) {
            String version = i == 0 ? earlier.getVersion() : current.toString();
            mvc.perform(post("/api/publications").header("X-AutoShorts", "1")
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("post", fields, "approved", i != 1, "version", version))))
                .andExpect(status().is(new int[] {400, 400, 200, 409}[i]));
        }
        assertEquals(2, posts.count());
        assertEquals("original", posts.findById(earlier.getId()).orElseThrow().getRemoteId());
        mvc.perform(get("/api/status"))
            .andExpect(jsonPath("$.publications[0].previousVersion").value(false))
            .andExpect(jsonPath("$.publications[1].previousVersion").value(true));
        verify(platforms, never()).upload(any(), any());
        Files.delete(current);
    }

    @Autowired
    Publisher publisher;

    private void batch(Map<String, Object> body, int expected) throws Exception {
        mvc.perform(post("/api/publications/all").header("X-AutoShorts", "1")
            .contentType("application/json").content(json.writeValueAsString(body)))
            .andExpect(status().is(expected));
    }

    @Test
    void approveAllOnceAndDispatchIndependently() throws Exception {
        Story story = submit();
        Path path = media.output();
        Files.createDirectories(path.getParent());
        Files.writeString(path, "whole video");
        story.setBackgroundCredit("Gameplay credit");
        story.setAssetStatus(AssetStatus.COMPLETE);
        story.setVideoPath(path.toString());
        stories.save(story);
        when(platforms.connections()).thenReturn(Map.of("YouTube", true, "Instagram", true, "TikTok", false));
        when(platforms.accountLabel("YouTube")).thenReturn("Channel");
        when(platforms.accountLabel("Instagram")).thenReturn("@profile");
        var yt = new java.util.HashMap<String, Object>(Map.of(
            "platform", "YouTube", "title", "My short", "caption", "Description", "privacy", "private",
            "accountLabel", "Channel", "storyId", story.getId()
        ));
        var ig = Map.of("platform", "Instagram", "title", "My reel", "accountLabel", "@profile",
            "caption", "Reel\n\nGameplay credit");
        var at = Instant.parse("2099-01-01T00:00:00Z");
        var body = new java.util.HashMap<String, Object>(Map.of(
            "storyId", story.getId(), "version", path.toString(), "scheduledAt", at,
            "approved", true, "posts", List.of(yt, ig)
        ));
        batch(body, 400); // Missing YouTube audience
        yt.put("kids", false);
        body.put("approved", false);
        batch(body, 400);
        body.put("approved", true);
        body.put("version", "stale");
        batch(body, 400);
        body.put("version", path.toString());
        yt.put("accountLabel", "Old channel");
        batch(body, 400);
        yt.put("accountLabel", "Channel");
        body.put("posts", List.of(yt));
        batch(body, 400);
        mvc.perform(post("/api/publications").header("X-AutoShorts", "1")
            .contentType("application/json").content(json.writeValueAsString(
                Map.of("version", path.toString(), "approved", true, "post", yt))))
            .andExpect(status().isBadRequest());
        body.put("posts", List.of(yt, yt));
        batch(body, 409);
        assertEquals(0, posts.count());
        body.put("posts", List.of(yt, ig));
        batch(body, 200);
        batch(body, 409);
        var queued = posts.findByStatus("SCHEDULED");
        assertEquals(2, queued.size());
        for (var p : queued) {
            assertEquals(at, p.getScheduledAt());
            assertEquals(("YouTube".equals(p.getPlatform()) ? "Description" : "Reel") + "\n\nGameplay credit", p.getCaption());
        }
        verify(platforms, never()).upload(any(), any());

        var both = new java.util.concurrent.CountDownLatch(2);
        when(platforms.upload(any(), any())).thenAnswer(call -> {
            Publication p = call.getArgument(0);
            both.countDown();
            if (!both.await(4, java.util.concurrent.TimeUnit.SECONDS)) throw new java.io.IOException("Serial dispatch");
            if ("Instagram".equals(p.getPlatform())) throw new java.io.IOException("private provider response");
            return "yt-id";
        });
        synchronized (publisher) {
            queued.forEach(p -> p.setScheduledAt(Instant.now().minusSeconds(2)));
            posts.saveAllAndFlush(queued);
            publisher.run();
        }
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(6)).untilAsserted(() -> {
            assertEquals(1, posts.findByStatus("SUBMITTED").size());
            assertEquals(1, posts.findByStatus("CHECK_ACCOUNT").size());
        });
        publisher.run();
        verify(platforms, times(2)).upload(any(), any());
        assertEquals("yt-id", posts.findByStatus("SUBMITTED").get(0).getRemoteId());
        var hold = posts.findByStatus("CHECK_ACCOUNT").get(0);
        assertEquals("Instagram", hold.getPlatform());
        assertFalse(hold.getMessage().contains("private provider response"));
        body.put("posts", List.of(ig));
        batch(body, 409);
        mvc.perform(delete("/api/publications/" + hold.getId()).header("X-AutoShorts", "1"))
            .andExpect(status().isOk());
        batch(body, 200);
        assertEquals(1, posts.findByStatus("SUBMITTED").size());
        assertEquals("Instagram", posts.findByStatus("SCHEDULED").get(0).getPlatform());
        Files.delete(path);
    }

    private Publication scheduleInstagram() throws Exception {
        Story story = submit();
        Path path = media.output();
        Files.createDirectories(path.getParent());
        Files.writeString(path, "whole video");
        story.setAssetStatus(AssetStatus.COMPLETE);
        story.setVideoPath(path.toString());
        story.setBackgroundCredit("Gameplay credit");
        stories.save(story);
        when(platforms.connections()).thenReturn(Map.of("Instagram", true));
        when(platforms.accountId("Instagram")).thenReturn("approved-id");
        var fields = Map.of("platform", "Instagram", "title", "My reel", "caption", "Saved",
            "attempts", 99, "retryAt", "2001-01-01T00:00:00Z");
        batch(Map.of("storyId", story.getId(), "version", path.toString(), "scheduledAt", "2099-01-01T00:00:00Z",
            "approved", true, "posts", List.of(fields)), 200);
        var p = posts.findAll().get(0);
        assertEquals(0, p.getAttempts());
        assertNull(p.getRetryAt());
        return p;
    }

    private Publication runAttempt(Publication post, String expected) {
        synchronized (publisher) {
            if (post.getRetryAt() == null) post.setScheduledAt(Instant.now().minusSeconds(3));
            else post.setRetryAt(Instant.now().minusSeconds(1));
            posts.saveAndFlush(post);
            publisher.run();
        }
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5))
            .until(() -> expected.equals(posts.findById(post.getId()).orElseThrow().getStatus()));
        return posts.findById(post.getId()).orElseThrow();
    }

    private Platforms.ProviderFailure temporaryOutage(long delay) {
        var error = mock(Platforms.ProviderFailure.class);
        when(error.retryable()).thenReturn(true);
        when(error.retryAfterSeconds()).thenReturn(delay);
        when(error.getMessage()).thenReturn("Temporary failure");
        return error;
    }

    @Test
    void instagramTestCanRecoverProcessingHoldButCannotPostOrReleaseAnUncertainPublish() throws Exception {
        var p = scheduleInstagram();
        String path = "/api/publications/" + p.getId();
        p.setStatus("CHECK_ACCOUNT");
        p.setMessage("Instagram failed while publishing the Reel");
        posts.saveAndFlush(p);
        mvc.perform(post(path + "/instagram-test").header("X-AutoShorts", "1"))
            .andExpect(status().isBadRequest());
        p.setMessage("Instagram failed while processing the video (Instagram stopped processing the Reel · subcode 2207077). Check the destination before clearing and resubmitting.");
        posts.saveAndFlush(p);
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.publications[0].instagramTestable").value(true));
        when(platforms.testReel(any(), any(), eq(false))).thenReturn("draft-123");
        mvc.perform(post(path + "/instagram-test")).andExpect(status().isForbidden());
        mvc.perform(post(path + "/instagram-test").header("X-AutoShorts", "1")).andExpect(status().isOk());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5))
            .until(() -> !posts.findByStatus("IG_READY").isEmpty());
        publisher.run();
        var draft = posts.findByStatus("IG_READY").get(0);
        assertNull(draft.getRemoteId());
        assertEquals("draft-123", draft.getInstagramDraft());
        verify(platforms, never()).upload(any(), any());
        verify(platforms, times(1)).testReel(any(), any(), eq(false));
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.publications[0].instagramDraft").doesNotExist());
        assertThrows(IllegalArgumentException.class, () -> publisher.approveInstagramDraft(p.getId(), false, draft.getDraftReadyAt()));
        assertThrows(IllegalArgumentException.class, () -> publisher.approveInstagramDraft(p.getId(), true, Instant.EPOCH));
        when(platforms.accountId("Instagram")).thenReturn("changed");
        assertThrows(IllegalArgumentException.class, () -> publisher.approveInstagramDraft(p.getId(), true, draft.getDraftReadyAt()));
        when(platforms.accountId("Instagram")).thenReturn("approved-id");
        when(platforms.publishReel("draft-123")).thenReturn("published");
        var approved = publisher.approveInstagramDraft(p.getId(), true, draft.getDraftReadyAt());
        assertEquals("published", runAttempt(approved, "SUBMITTED").getRemoteId());
        verify(platforms).publishReel("draft-123");
        verify(platforms, never()).upload(any(), any());
        assertEquals(1, posts.count());
        Files.deleteIfExists(Path.of(p.getVersion()));
    }

    @Test
    void hostedTestRequiresOptInAndStopsAtDraft() throws Exception {
        var p = scheduleInstagram();
        p.setStatus("IG_TEST_FAILED");
        posts.saveAndFlush(p);
        String path = "/api/publications/" + p.getId() + "/instagram-test?temporaryLink=true";
        mvc.perform(post(path).header("X-AutoShorts", "1")).andExpect(status().isBadRequest());
        verify(platforms, never()).testReel(any(), any(), anyBoolean());
        when(platforms.temporaryReelLinkEnabled()).thenReturn(true);
        when(platforms.testReel(any(), any(), eq(true))).thenReturn("hosted-draft");
        mvc.perform(post(path).header("X-AutoShorts", "1")).andExpect(status().isOk());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5))
            .until(() -> !posts.findByStatus("IG_READY").isEmpty());
        publisher.run();
        verify(platforms, never()).publishReel(any());
        verify(platforms, never()).upload(any(), any());
        Files.deleteIfExists(Path.of(p.getVersion()));
    }

    @Test
    void delayedAttemptsSurviveRecoveryAndStopAfterSuccess() throws Exception {
        var post = scheduleInstagram();
        var error = temporaryOutage(0);
        when(platforms.upload(any(), any())).thenThrow(error).thenThrow(error).thenReturn("reel-id");
        Instant start = Instant.now();
        var first = runAttempt(post, "SCHEDULED");
        assertEquals(1, first.getAttempts());
        assertTrue(first.getRetryAt().isAfter(start.plusSeconds(59)));
        assertTrue(first.getRetryAt().isBefore(Instant.now().plusSeconds(61)));
        publisher.recover();
        publisher.run();
        verify(platforms, times(1)).upload(any(), any());
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.publications[0].retryAt").isNotEmpty())
            .andExpect(jsonPath("$.publications[0].approvedAccount").doesNotExist());
        var second = runAttempt(first, "SCHEDULED");
        assertTrue(second.getRetryAt().isAfter(start.plusSeconds(119)));
        assertEquals(2, second.getAttempts());
        var success = runAttempt(second, "SUBMITTED");
        assertEquals(3, success.getAttempts());
        assertEquals("reel-id", success.getRemoteId());
        assertEquals("Saved\n\nGameplay credit", success.getCaption());
        assertEquals(first.getScheduledAt(), success.getScheduledAt());
        assertNull(success.getMessage());
        assertNull(success.getRetryAt());
        assertEquals(1, posts.count());
        publisher.run();
        verify(platforms, times(3)).upload(any(), any());
        Files.delete(Path.of(success.getVersion()));
    }

    @Test
    void cancelQueuedRetryAndRespectProviderDelay() throws Exception {
        var post = scheduleInstagram();
        var error = temporaryOutage(300);
        when(platforms.upload(any(), any())).thenThrow(error);
        Instant start = Instant.now();
        var waiting = runAttempt(post, "SCHEDULED");
        assertTrue(waiting.getRetryAt().isAfter(start.plusSeconds(299)));
        publisher.cancel(waiting.getId());
        publisher.run();
        verify(platforms, times(1)).upload(any(), any());
        var cancelled = posts.findById(post.getId()).orElseThrow();
        assertEquals("CLOSED", cancelled.getStatus());
        assertNull(cancelled.getRetryAt());
        Files.delete(Path.of(post.getVersion()));
    }

    @Test
    void retryBudgetIsBounded() throws Exception {
        var post = scheduleInstagram();
        var error = temporaryOutage(0);
        when(platforms.upload(any(), any())).thenThrow(error);
        var waiting = runAttempt(post, "SCHEDULED");
        waiting = runAttempt(waiting, "SCHEDULED");
        var failed = runAttempt(waiting, "FAILED");
        assertNull(failed.getRetryAt());
        assertEquals(3, failed.getAttempts());
        publisher.run();
        verify(platforms, times(3)).upload(any(), any());
        publisher.cancel(failed.getId());
        Files.delete(Path.of(post.getVersion()));
    }

    @Test
    void accountChangeBlocksRetry() throws Exception {
        var post = scheduleInstagram();
        var error = temporaryOutage(0);
        when(platforms.upload(any(), any())).thenThrow(error);
        var waiting = runAttempt(post, "SCHEDULED");
        when(platforms.accountId("Instagram")).thenReturn("other-id");
        runAttempt(waiting, "CHECK_ACCOUNT");
        verify(platforms, times(1)).upload(any(), any());
        Files.delete(Path.of(post.getVersion()));
    }

    @Test
    void publishRequiresReviewAndBlocksDuplicates() throws Exception {
        Story s = submit();
        s.setBackgroundCredit("Example gameplay credit");
        Path path = media.output();
        Files.createDirectories(path.getParent());
        Files.writeString(path, "sample");
        s.setAssetStatus(AssetStatus.COMPLETE);
        s.setVideoPath(path.toString());
        stories.save(s);
        var postData = Map.of(
            "platform",
            "YouTube",
            "privacy",
            "private",
            "kids",
            false,
            "title",
            "Example",
            "caption",
            "Sample",
            "storyId",
            s.getId(),
            "scheduledAt",
            "2099-01-01T00:00:00Z"
        );
        for (int i = 0; i < 3; i++) {
            String payload = json.writeValueAsString(
                Map.of("approved", i > 0, "post", postData, "version", path.toString())
            );
            mvc.perform(
                post("/api/publications")
                    .header("X-AutoShorts", "1")
                    .contentType("application/json")
                    .content(payload)
            ).andExpect(status().is(new int[] { 400, 200, 409 }[i]));
        }
        assertEquals("Sample\n\nExample gameplay credit", posts.findAll().get(0).getCaption());
        mvc.perform(delete("/api/stories/" + s.getId()).header("X-AutoShorts", "1")).andExpect(
            status().isBadRequest()
        );
        mvc.perform(
            delete("/api/publications/" + posts.findAll().get(0).getId()).header("X-AutoShorts", "1")
        ).andExpect(status().isOk());
        assertEquals("CLOSED", posts.findAll().get(0).getStatus());
        Files.deleteIfExists(path);
    }

    @Test
    void batchValidatesAllBeforeImportAndReusesDuplicates() throws Exception {
        var batch = post("/api/stories/batch").header("X-AutoShorts", "1").contentType("application/json");
        String one = "First title\nStory one";
        mvc.perform(
            batch.content(json.writeValueAsString(Map.of("stories", java.util.List.of(one, "Missing body"))))
        ).andExpect(status().isBadRequest());
        assertEquals(0, stories.count());
        mvc.perform(
            batch.content(
                json.writeValueAsString(Map.of("stories", java.util.List.of(one, "Second title\nStory two", one)))
            )
        )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[2].created").value(false));
        assertEquals(2, stories.count());
    }

    @Test
    void exportAndManualTrackingNeverSubmit() throws Exception {
        Story s = submit();
        Path path = media.output();
        Files.createDirectories(path.getParent());
        Files.writeString(path, "test movie");
        s.setVideoPath(path.toString());
        s.setAssetStatus(AssetStatus.COMPLETE);
        stories.save(s);
        var fields = Map.of(
            "storyId",
            s.getId(),
            "title",
            "Test",
            "caption",
            "Edited #caption",
            "version",
            path.toString(),
            "platform",
            "TikTok",
            "scheduledAt",
            "2099-03-04T07:00:00Z"
        );
        var task = mvc
            .perform(
                post("/api/exports")
                    .header("X-AutoShorts", "1")
                    .contentType("application/json")
                    .content(json.writeValueAsString(fields))
            )
            .andReturn();
        var bytes = mvc
            .perform(asyncDispatch(task))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            assertTrue(zip.getNextEntry().getName().endsWith(".mp4"));
            assertEquals("test movie", new String(zip.readAllBytes()));
            assertEquals("title.txt", zip.getNextEntry().getName());
            assertEquals("caption.txt", zip.getNextEntry().getName());
            assertEquals("Edited #caption", new String(zip.readAllBytes()));
            assertNull(zip.getNextEntry());
        }
        s.setBackgroundCredit("Example credit");
        stories.save(s);
        mvc.perform(
            post("/api/publications/manual")
                .header("X-AutoShorts", "1")
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("post", fields, "version", path.toString())))
        )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("MANUAL_PLAN"))
            .andExpect(jsonPath("$.caption").value("Edited #caption\n\nExample credit"));
        mvc.perform(
            post("/api/publications/" + posts.findAll().get(0).getId() + "/posted").header("X-AutoShorts", "1")
        )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("POSTED_MANUALLY"));
        verify(platforms, never()).upload(any(), any());
        Files.delete(path);
    }
}
