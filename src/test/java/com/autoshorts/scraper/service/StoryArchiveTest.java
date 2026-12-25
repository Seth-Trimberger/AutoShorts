package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.repository.StoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StoryArchiveTest {
    private final StoryRepository repository = mock(StoryRepository.class);
    private final StoryArchive archive = new StoryArchive(repository);

    @Test
    void reusesAnOlderScrapedStoryDespiteDifferentParagraphBreaks() {
        Story existing = new Story();
        existing.setRedditId("reddit123");
        existing.setTitle("A neighborhood story");
        existing.setContent("One paragraph. Another paragraph.");
        when(repository.findByContentFingerprintIsNullAndTitleIgnoreCaseOrderByIdAsc(existing.getTitle()))
                .thenReturn(List.of(existing));

        Story draft = new StoryProcessor().preparePastedStory(
                "A neighborhood story\n\nOne paragraph.\n\nAnother paragraph.");
        StoryArchive.SaveResult result = archive.saveIfNew(draft);

        assertFalse(result.created());
        assertSame(existing, result.story());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void reusesTheWinnerWhenTheDatabaseRejectsAConcurrentDuplicate() {
        Story draft = new StoryProcessor().preparePastedStory("A neighborhood story\nI found a key.");
        Story existing = new Story();
        existing.setRedditId("reddit123");
        when(repository.findByContentFingerprint(any()))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(repository.saveAndFlush(draft)).thenThrow(new DataIntegrityViolationException("duplicate"));

        StoryArchive.SaveResult result = archive.saveIfNew(draft);

        assertFalse(result.created());
        assertSame(existing, result.story());
    }
}
