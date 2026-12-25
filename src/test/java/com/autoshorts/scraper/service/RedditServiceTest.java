package com.autoshorts.scraper.service;

import com.autoshorts.scraper.config.AutoShortsProperties;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class RedditServiceTest {

    @TempDir
    Path directory;

    @Test
    void logsResponseAndSelectorCountsWithoutSavingByDefault(CapturedOutput output) throws Exception {
        AutoShortsProperties properties = properties(false);
        String html = "<title>Post</title><h1>Story</h1><div slot='text-body'>Story body</div>";

        var doc = new RedditService(properties).parseResponse(response(200, html), 12);

        assertEquals("Story", doc.selectFirst("h1").text());
        assertTrue(output.getOut().contains("status=200 contentType=text/html charset=UTF-8"));
        assertTrue(output.getOut().contains("elapsedMs=12"));
        assertTrue(output.getOut().contains("h1=1 bodyById=0 bodyBySlot=1"));
        assertFalse(Files.exists(directory.resolve("scrapes")));
    }

    @Test
    void logsChangedTagAndEmbeddedDataWithoutClaimingACause(CapturedOutput output) throws Exception {
        String html = """
                <h1>Story</h1><section slot="text-body">Story body</section>
                <script type="application/json">{"title":"Story"}</script>
                """;
        new RedditService(properties(false)).parseResponse(response(200, html), 1);

        assertTrue(output.getOut().contains("bodyBySlot=0 bodyByIdAnyTag=0 bodyBySlotAnyTag=1"));
        assertTrue(output.getOut().contains("scripts=1 embeddedJson=1"));
        assertTrue(output.getOut().contains("missing matches alone do not establish the cause"));
    }

    @Test
    void savesExactResponseBytesAndLogsEmptyPage(CapturedOutput output) throws Exception {
        String html = "<html>\r\n<title>Reddit</title>\r\n</html>";
        new RedditService(properties(true)).parseResponse(response(200, html), 1);

        try (var files = Files.list(directory.resolve("scrapes"))) {
            Path saved = files.findFirst().orElseThrow();
            assertArrayEquals(html.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(saved));
        }
        assertTrue(output.getOut().contains("REDDIT SNAPSHOT path="));
        assertTrue(output.getOut().contains("h1=0 bodyById=0 bodyBySlot=0"));
    }

    @Test
    void savesAndDiagnosesErrorResponsesBeforeRejectingThem(CapturedOutput output) throws Exception {
        String html = "<title>Blocked</title><p>You've been blocked by network security.</p>";
        HttpStatusException exception = assertThrows(HttpStatusException.class,
                () -> new RedditService(properties(true)).parseResponse(response(403, html), 10));

        assertEquals(403, exception.getStatusCode());
        assertTrue(output.getOut().contains("accessCheckText=true"));
        assertTrue(output.getOut().contains("REDDIT SNAPSHOT path="));
    }

    @Test
    void identifiesJavaScriptChallengeEvenWithSuccessfulHttpStatus(CapturedOutput output) throws Exception {
        String html = """
                <title>Reddit</title>
                <form><input type="hidden" name="js_challenge"><input type="hidden" name="jsc_token"></form>
                <script>document.forms[0].submit()</script>
                """;
        new RedditService(properties(false)).parseResponse(response(200, html), 1);

        assertTrue(output.getOut().contains("status=200"));
        assertTrue(output.getOut().contains("javascriptChallengeForm=true"));
        assertTrue(output.getOut().contains("REDDIT CHALLENGE"));
    }

    @Test
    void snapshotWriteFailureDoesNotStopParsing(CapturedOutput output) throws Exception {
        AutoShortsProperties properties = properties(true);
        Path file = Files.createFile(directory.resolve("not-a-directory"));
        properties.getScraping().setDiagnosticsDir(file.toString());

        var doc = new RedditService(properties).parseResponse(
                response(200, "<h1>Story</h1><div slot='text-body'>Body</div>"), 1);

        assertEquals("Story", doc.selectFirst("h1").text());
        assertTrue(output.getOut().contains("REDDIT SNAPSHOT could not save HTML"));
    }

    private AutoShortsProperties properties(boolean saveHtml) {
        AutoShortsProperties properties = new AutoShortsProperties();
        properties.getScraping().setSaveHtml(saveHtml);
        properties.getScraping().setDiagnosticsDir(directory.resolve("scrapes").toString());
        return properties;
    }

    private Connection.Response response(int status, String html) throws Exception {
        Connection.Response response = mock(Connection.Response.class);
        when(response.statusCode()).thenReturn(status);
        when(response.statusMessage()).thenReturn(status == 200 ? "OK" : "Forbidden");
        when(response.contentType()).thenReturn("text/html");
        when(response.charset()).thenReturn("UTF-8");
        when(response.url()).thenReturn(URI.create("https://www.reddit.com/comments/example/").toURL());
        when(response.bodyAsBytes()).thenReturn(html.getBytes(StandardCharsets.UTF_8));
        when(response.parse()).thenReturn(Jsoup.parse(html));
        return response;
    }
}
