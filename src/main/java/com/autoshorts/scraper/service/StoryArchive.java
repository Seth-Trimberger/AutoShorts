package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.repository.StoryRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class StoryArchive {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private final StoryRepository repository;

    public StoryArchive(StoryRepository repository) {
        this.repository = repository;
    }

    public SaveResult saveIfNew(Story story) {
        String fingerprint = fingerprint(story.getTitle(), story.getContent());
        if (story.getRedditId() == null) {
            story.setRedditId("paste-" + fingerprint);
        }
        story.setContentFingerprint(fingerprint);

        Optional<Story> existing = findExisting(story);
        if (existing.isEmpty()) {
            // Older stories have no fingerprint. Check their stored narration without changing their IDs.
            existing = repository.findByContentFingerprintIsNullAndTitleIgnoreCaseOrderByIdAsc(
                            normalize(story.getTitle())).stream()
                    .filter(candidate -> candidate.getContent() != null)
                    .filter(candidate -> fingerprint(candidate.getTitle(), candidate.getContent()).equals(fingerprint))
                    .findFirst();
        }
        if (existing.isPresent()) {
            return new SaveResult(existing.get(), false);
        }

        try {
            return new SaveResult(repository.saveAndFlush(story), true);
        } catch (DataIntegrityViolationException e) {
            // A concurrent import may have committed after the lookup. The unique columns prevent a second row.
            return findExisting(story).map(saved -> new SaveResult(saved, false)).orElseThrow(() -> e);
        }
    }

    private Optional<Story> findExisting(Story story) {
        return repository.findByRedditId(story.getRedditId())
                .or(() -> repository.findByContentFingerprint(story.getContentFingerprint()));
    }

    private String fingerprint(String title, String body) {
        String content = normalize(title) + "\n" + normalize(body);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private String normalize(String text) {
        return WHITESPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll(" ").strip();
    }

    public record SaveResult(Story story, boolean created) {
    }
}
