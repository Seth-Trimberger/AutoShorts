package com.autoshorts.scraper.web;

import com.autoshorts.scraper.Model.*;
import com.autoshorts.scraper.publishing.*;
import com.autoshorts.scraper.repository.*;
import com.autoshorts.scraper.service.*;
import com.autoshorts.scraper.service.video.*;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StudioController {

    private final StoryRepository stories;
    private final QueueRepository queue;
    private final SettingsRepository settings;
    private final StoryProcessor parser;
    private final StoryArchive archive;
    private final StudioOptions options;
    private final VideoPipelineOrchestrator renders;
    private final MediaFiles files;
    private final QueueProcessor imports;
    private final RedditApi reddit;
    private final Platforms platforms;
    private final Publisher publisher;
    private final PublicationRepository publications;
    private final ObjectMapper json;
    private final TtsService tts;
    private final Map<String, byte[]> samples = new HashMap<>();
    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");

    record Input(String text, String url, StudioSettings options) {}

    record Approval(Publication post, boolean approved, String version) {}

    @GetMapping("/status")
    public Map<String, Object> status() {
        var library = all();
        var versions = new HashMap<Long, String>();
        library.forEach(story -> versions.put(story.getId(), story.getVideoPath()));
        var history = publications.findAll(NEWEST);
        history.forEach(p -> p.setPreviousVersion(p.completedOnEarlierVersion(versions.get(p.getStoryId()))));
        var result = new LinkedHashMap<String, Object>(Map.of(
            "settings",
            settings.current(),
            "voices",
            voices(),
            "backgrounds",
            options.backgrounds(),
            "attributions",
            StudioOptions.ATTRIBUTIONS,
            "reddit",
            reddit.ready(),
            "platforms",
            platforms.connections(),
            "timezone",
            ZoneId.systemDefault().toString(),
            "stories",
            library,
            "queue",
            items(),
            "publications",
            history
        ));
        VoiceResolver resolver = options.voices();
        result.put("narrators", resolver.catalog().stream().map(v -> Map.of(
            "id", v.id(), "name", v.name(), "style", v.style(),
            "paid", v.paid(), "available", resolver.available(v)
        )).toList());
        result.put("defaultVoice", resolver.randomDefault() ? "random" : resolver.resolveVoice(null));
        return result;
    }

    @PostMapping("/cleanup")
    public int cleanup() throws IOException {
        synchronized (renders) {
            return files.clean(all());
        }
    }

    @GetMapping("/voices")
    public List<String> voices() {
        var resolver = options.voices();
        return resolver.catalog().stream().filter(resolver::available).map(VoiceResolver.Voice::id).toList();
    }

    // A fixed script makes previews comparable and bounds synthesis to one sample per voice per run.
    @PostMapping(value = "/voices/preview", produces = "audio/mpeg")
    public byte[] preview(@RequestParam String voice) {
        var narrator = options.voices().require(voice);
        synchronized (samples) {
            if (samples.containsKey(voice)) return samples.get(voice);
            try {
                // Paid previews survive restarts. The dot keeps them outside the story ID namespace.
                String sampleId = narrator.paid() ? ".preview-" + narrator.name() : "preview-" + UUID.randomUUID();
                Path file = tts.synthesize(sampleId,
                    "My sister told me to stay away from her wedding. Then I found out who sent the invitation.",
                    narrator.id());
                try {
                    byte[] audio = Files.readAllBytes(file);
                    samples.put(voice, audio);
                    return audio;
                } finally {
                    if (!narrator.paid()) {
                        Files.deleteIfExists(file);
                        Files.deleteIfExists(NarrationCache.receipt(file));
                    }
                }
            } catch (ElevenLabsSpeech.SpeechException e) {
                throw new IllegalArgumentException(e.getMessage());
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IllegalArgumentException("Could not preview " + narrator.name()
                    + ". Check the speech service, network and FFmpeg.");
            }
        }
    }

    @GetMapping("/stories")
    public List<Story> all() {
        return stories.findAll(NEWEST);
    }

    @GetMapping("/queue")
    public List<QueueItem> items() {
        return queue.findAll(NEWEST);
    }

    @GetMapping("/videos")
    public List<Story> library() {
        return all().stream().filter(files::available).toList();
    }

    @PutMapping("/settings")
    public StudioSettings update(@RequestBody StudioSettings config) {
        return settings.save(options.validate(config));
    }

    @PostMapping("/stories")
    public Story submit(@RequestBody Input input) {
        if (input.text() == null || input.text().length() > 50000) throw new IllegalArgumentException(
            "Enter up to 50,000 characters."
        );
        Story s = parser.preparePastedStory(input.text());
        s.configure(options.validate(input.options() == null ? settings.current() : input.options()));
        s.setImmediate(true);
        return archive.saveIfNew(s).story();
    }

    record Batch(List<String> stories, StudioSettings options) {}

    record Imported(Long id, boolean created) {}

    @PostMapping("/stories/batch")
    public List<Imported> batch(@RequestBody Batch input) {
        if (
            input.stories() == null || input.stories().isEmpty() || input.stories().size() > 25
        ) throw new IllegalArgumentException("Include between 1 and 25 stories.");
        var config = options.validate(input.options() == null ? settings.current() : input.options());
        List<Story> drafts = new ArrayList<>();
        for (String text : input.stories()) {
            try {
                if (text == null || text.length() > 50000) throw new IllegalArgumentException(
                    "Enter up to 50,000 characters."
                );
                Story story = parser.preparePastedStory(text);
                story.configure(config);
                story.setImmediate(true);
                drafts.add(story);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Story " + (drafts.size() + 1) + " — " + e.getMessage());
            }
        }
        return drafts
            .stream()
            .map(archive::saveIfNew)
            .map(saved -> new Imported(saved.story().getId(), saved.created()))
            .toList();
    }

    @PostMapping("/queue")
    public QueueItem add(@RequestBody Input input) throws IOException {
        if (!reddit.ready()) throw new IllegalArgumentException(
            "URL imports are off. Paste the post title and story text."
        );
        QueueItem item = new QueueItem();
        item.setUrl(RedditApi.canonical(input.url()));
        item.setImmediate(true);
        item.setOptionsJson(
            json.writeValueAsString(
                options.validate(input.options() == null ? settings.current() : input.options())
            )
        );
        return queue.saveAndFlush(item);
    }

    @PostMapping("/queue/{id}/{action}")
    public QueueItem queueAction(@PathVariable Long id, @PathVariable String action) {
        synchronized (imports) {
            var item = queue.findById(id).orElseThrow();
            if ("retry".equals(action)) {
                if (!reddit.ready()) throw new IllegalArgumentException(
                    "URL imports are off. Paste the post title and story text."
                );
                item.setUrl(RedditApi.canonical(item.getUrl()));
                item.setImmediate(true);
                item.setStatus(QueueItem.PENDING);
                item.setAttempts(0);
                item.setErrorMessage(null);
            } else if ("cancel".equals(action) && item.getStatus() == QueueItem.PENDING) item.setStatus(
                QueueItem.CANCELLED
            );
            else throw new IllegalArgumentException("Action unavailable.");
            return queue.save(item);
        }
    }

    private void ensureUnscheduled(Long id) {
        if (
            publications.existsByStoryIdAndStatusIn(id, List.of("SCHEDULED", "SENDING", "MANUAL_PLAN", "IG_TESTING", "IG_READY"))
        ) throw new IllegalArgumentException(
            "Cancel any scheduled publications or wait for uploads to finish first."
        );
    }

    @GetMapping("/stories/{id}/narration")
    public NarrationCache.Status narration(@PathVariable Long id, @RequestParam String voice) throws IOException {
        Story story = renders.editable(id);
        return NarrationCache.status(options.properties(), story.getRedditId(), options.voices().require(voice),
            NarrationScript.build(story.getTitle(), story.getContent()));
    }

    @PostMapping("/stories/{id}/render")
    public Story render(@PathVariable Long id, @RequestBody(required = false) StudioSettings config) {
        synchronized (publisher) {
            ensureUnscheduled(id);
            return renders.enqueue(id, config == null ? settings.current() : config);
        }
    }

    @PostMapping("/stories/{id}/cancel")
    public void cancel(@PathVariable Long id) {
        renders.cancel(id);
    }

    @DeleteMapping("/stories/{id}")
    public void delete(@PathVariable Long id) throws IOException {
        synchronized (publisher) {
            synchronized (renders) {
                ensureUnscheduled(id);
                Story story = renders.editable(id);
                files.remove(story);
                stories.delete(story);
            }
        }
    }

    @GetMapping("/videos/{id}")
    public ResponseEntity<FileSystemResource> video(
        @PathVariable Long id,
        @RequestParam(defaultValue = "1") int part,
        @RequestParam(defaultValue = "false") boolean download
    ) {
        var path = files.video(stories.findById(id).orElseThrow(), part);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("video/mp4"))
            .header(
                "Content-Disposition",
                (download ? "attachment" : "inline") + "; filename=\"short-" + id + ".mp4\""
            )
            .body(new FileSystemResource(path));
    }

    @PostMapping("/backgrounds")
    public Map<String, String> upload(@RequestParam MultipartFile file) throws IOException {
        String original = Objects.toString(file.getOriginalFilename(), "");
        if (file.isEmpty() || !original.matches("(?i).+\\.(mov|mp4|webm)")) throw new IllegalArgumentException(
            "Choose an MP4, WebM or MOV video."
        );
        String name =
            "upload-" +
            UUID.randomUUID().toString().substring(0, 10) +
            "-" +
            original.replaceAll("[^a-zA-Z0-9_.-]", "_");
        if (name.length() > 200) throw new IllegalArgumentException("Shorten the video filename.");
        Path tmp = Files.createTempFile(options.directory(), "background-", ".tmp");
        try {
            file.transferTo(tmp);
            if (!validMedia(tmp)) throw new IllegalArgumentException("Upload a readable background video.");
            Files.move(tmp, options.directory().resolve(name));
        } finally {
            Files.deleteIfExists(tmp);
        }
        return Map.of("name", name);
    }

    private boolean validMedia(Path path) throws IOException {
        try (var in = Files.newInputStream(path)) {
            byte[] b = in.readNBytes(12);
            return (
                b.length == 12 &&
                ((b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') ||
                    (b[0] == 26 && b[1] == 69 && b[2] == -33 && b[3] == -93))
            );
        }
    }

    @GetMapping("/backgrounds/{name}")
    public ResponseEntity<FileSystemResource> background(@PathVariable String name) {
        if (!options.backgrounds().contains(name)) throw new NoSuchElementException();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(name.endsWith(".webm") ? "video/webm" : "video/mp4"))
            .body(new FileSystemResource(options.directory().resolve(name)));
    }

    record PackageRequest(Long storyId, Integer part, String version, String title, String caption) {}

    @PostMapping("/exports")
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> export(
        @RequestBody PackageRequest item
    ) {
        if (
            item.storyId() == null ||
            item.title() == null ||
            item.title().length() > 100 ||
            item.caption() == null ||
            item.caption().length() > 2200
        ) throw new IllegalArgumentException("Review title and caption.");
        var s = stories.findById(item.storyId()).orElseThrow();
        if (!Objects.equals(item.version(), s.getVideoPath())) throw new IllegalArgumentException(
            "Reopen this video to export its current version."
        );
        Path file = files.video(s, item.part() == null ? 1 : item.part());
        String caption = s.creditedCaption(item.caption());
        String credit = s.getBackgroundCredit();
        String name = "story-" + item.storyId();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("application/zip"))
            .header("Content-Disposition", "attachment; filename=" + name + ".zip")
            .body(out -> {
                try (var zip = new java.util.zip.ZipOutputStream(out)) {
                    zip.setLevel(0);
                    zip.putNextEntry(new java.util.zip.ZipEntry(name + ".mp4"));
                    Files.copy(file, zip);
                    zip.putNextEntry(new java.util.zip.ZipEntry("title.txt"));
                    zip.write(item.title().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.putNextEntry(new java.util.zip.ZipEntry("caption.txt"));
                    zip.write(caption.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    if (credit != null && !credit.isBlank()) {
                        zip.putNextEntry(new java.util.zip.ZipEntry("comment.txt"));
                        zip.write(credit.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            });
    }

    @PostMapping("/publications/manual")
    public Publication manual(@RequestBody Approval approval) {
        return publisher.manual(approval.post(), approval.version());
    }

    @PostMapping("/publications/{id}/posted")
    public Publication posted(@PathVariable Long id) {
        return publisher.posted(id);
    }

    @GetMapping("/tiktok")
    public JsonNode creator() throws Exception {
        return platforms.creator();
    }

    record BatchApproval(Long storyId, String version, boolean approved, Instant scheduledAt, List<Publication> posts) {}

    @PostMapping("/publications/all")
    public List<Publication> publishAll(@RequestBody BatchApproval approval) {
        return publisher.scheduleAll(
            approval.storyId(), approval.version(), approval.approved(), approval.scheduledAt(), approval.posts()
        );
    }

    @PostMapping("/publications")
    public Publication publish(@RequestBody Approval approval) {
        if (approval.post() == null) throw new IllegalArgumentException("Choose a video.");
        return publisher.schedule(approval.post(), approval.approved(), approval.version());
    }

    @PostMapping("/publications/{id}/instagram-test")
    public void testInstagram(@PathVariable Long id, @RequestParam(defaultValue = "false") boolean temporaryLink) {
        publisher.testInstagram(id, temporaryLink);
    }

    record DraftApproval(boolean approved, Instant testedAt) {}

    @PostMapping("/publications/{id}/instagram-publish")
    public Publication publishDraft(@PathVariable Long id, @RequestBody DraftApproval approval) {
        return publisher.approveInstagramDraft(id, approval.approved(), approval.testedAt());
    }

    @GetMapping("/publications/{id}/receipt")
    public Platforms.Receipt receipt(@PathVariable Long id) throws Exception {
        var post = publications.findById(id).orElseThrow();
        try {
            return platforms.inspect(post);
        } catch (IOException | IllegalStateException ex) {
            throw new IllegalArgumentException("Could not verify this post. Check the platform connection.");
        }
    }

    @DeleteMapping("/publications/{id}")
    public void unschedule(@PathVariable Long id) {
        publisher.cancel(id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException e) {
        return Map.of("message", e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> missing() {
        return Map.of("message", "Item not found.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> duplicate() {
        return Map.of("message", "This item is already in the queue or publishing history.");
    }
}
