package com.autoshorts.scraper.service;

import static org.junit.jupiter.api.Assertions.*;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.service.video.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImportAndCaptionTest {

    @Test
    void credentialsAloneNeverEnableRedditImports() {
        var env = new org.springframework.mock.env.MockEnvironment()
            .withProperty("REDDIT_TOKEN", "dummy")
            .withProperty("REDDIT_USER_AGENT", "AutoShortsTest");
        var mapper = new ObjectMapper();
        var api = new RedditApi(env, mapper, new TokenSource(env, mapper));
        assertFalse(api.ready());
        assertThrows(IllegalStateException.class, () -> api.discover("example"));
        env.setProperty("REDDIT_IMPORTS_ENABLED", "true");
        assertTrue(api.ready());
    }

    @Test
    void onlyRedditPermalinks() {
        assertEquals(
            "https://www.reddit.com/comments/abc/",
            RedditApi.canonical("https://old.reddit.com/r/a/comments/ABC/title/?x")
        );
        assertThrows(IllegalArgumentException.class, () ->
            RedditApi.canonical("https://reddit.com@elsewhere.net/comments/abc")
        );
        assertThrows(IllegalArgumentException.class, () -> RedditApi.canonical("http://localhost/comments/abc/"));
    }

    @Test
    void missingPostIsNotProcessed() throws Exception {
        var json = new ObjectMapper();
        assertThrows(IllegalStateException.class, () -> RedditApi.parse(json.readTree("{}"), "abc"));
        var post = json.readTree("{\"title\":\"Title\",\"id\":\"abc\",\"selftext\":\"A new story\"}");
        assertEquals("A new story", RedditApi.parse(post, "abc").getContent());
    }

    @Test
    void missingWordsDoNotCauseOverlappingCaptions(@TempDir Path directory) throws Exception {
        var input = Files.writeString(
            directory.resolve("sample.json"),
            "{\"segments\":[{\"start\":13,\"end\":16,\"words\":[{\"start\":13,\"end\":16,\"word\":\"last\"}]}]}"
        );
        var aligner = new ScriptCaptionAligner(new AutoShortsProperties(), new NoOpCaptionPolishStrategy());
        var cues = aligner.buildCues(input, "We cross the lake. We go home. The last.");
        assertTrue(cues.get(0).start() < 1);
        for (int i = 1; i < cues.size(); i++) assertTrue(cues.get(i).start() >= cues.get(i - 1).end());
    }
}
