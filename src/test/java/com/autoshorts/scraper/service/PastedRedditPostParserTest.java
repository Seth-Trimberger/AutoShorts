package com.autoshorts.scraper.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PastedRedditPostParserTest {
    @Test
    void keepsParagraphsAndBulletsWhileExcludingFlairAndReplies() {
        var post = PastedRedditPostParser.parse("""
                Skip to main content
                A story about my town : r/example

                Open chat
                u/storywriter

                A story about my town

                Getting started 🌱
                Here is what happened.

                - I stopped by the bakery.
                - I met an old friend.

                Upvote
                5

                Downvote

                8
                Go to comments
                Share
                Ad
                Comments Section
                The reply belongs to a different author.
                """);

        assertEquals("A story about my town", post.title());
        assertEquals("""
                Here is what happened.

                - I stopped by the bakery.
                - I met an old friend.""", post.body());
    }

    @Test
    void keepsTheFirstBodyLineWithoutFlairAndAcceptsAbbreviatedCounts() {
        var post = PastedRedditPostParser.parse("""
                Skip to main content
                My first day : r/example
                Back
                u/storywriter

                My first day

                Upvote
                That is what the first sign said.

                Here is the rest of the story.

                Upvote
                1.5K
                Downvote
                1.8K
                Go to comments
                """.replace("\n", "\r\n"));

        assertEquals("""
                Upvote
                That is what the first sign said.

                Here is the rest of the story.""", post.body());
    }

    @Test
    void rejectsIncompletePasteRatherThanTreatingEverythingAfterTheTitleAsTheStory() {
        assertThrows(IllegalArgumentException.class, () -> PastedRedditPostParser.parse("""
                My first day : r/example
                u/storywriter
                My first day
                A partial story.
                """));
    }

    @Test
    void rejectsATitleOnlyPost() {
        assertThrows(IllegalArgumentException.class, () -> PastedRedditPostParser.parse("""
                My first day : r/example
                u/storywriter
                My first day
                Upvote
                Downvote
                Go to comments
                """));
    }
}
