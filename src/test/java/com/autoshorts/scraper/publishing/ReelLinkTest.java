package com.autoshorts.scraper.publishing;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReelLinkTest {
    @Test
    void approvedVideoOnlyWithRangesAndExpiry(@TempDir Path dir) throws Exception {
        var client = HttpClient.newHttpClient();
        var body = HttpResponse.BodyHandlers.ofString();
        URI url;
        try (var link = new ReelLink(Files.writeString(dir.resolve("video.mp4"), "0123456789"))) {
            url = link.local();
            var head = client.send(HttpRequest.newBuilder(url).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), body);
            assertEquals("10", head.headers().firstValue("Content-Length").orElseThrow());
            assertEquals("video/mp4", head.headers().firstValue("Content-Type").orElseThrow());
            for (String forbidden : new String[]{"/", "/api/status", "/private/accounts.properties", url.getPath() + "/extra"}) {
                assertEquals(404, client.send(HttpRequest.newBuilder(url.resolve(forbidden)).build(), body).statusCode());
            }
            assertEquals(404, client.send(HttpRequest.newBuilder(url).DELETE().build(), body).statusCode());
            assertEquals("0123456789", client.send(HttpRequest.newBuilder(url).build(), body).body());
            var range = client.send(HttpRequest.newBuilder(url).header("Range", "bytes=2-5").build(), body);
            assertEquals(206, range.statusCode());
            assertEquals("bytes 2-5/10", range.headers().firstValue("Content-Range").orElseThrow());
            assertEquals("2345", range.body());
            assertEquals("789", client.send(HttpRequest.newBuilder(url).header("Range", "bytes=-3").build(), body).body());
            assertEquals(416, client.send(HttpRequest.newBuilder(url).header("Range", "bytes=11-").build(), body).statusCode());
        }
        assertThrows(IOException.class, () -> client.send(HttpRequest.newBuilder(url).build(), body));
    }
}
