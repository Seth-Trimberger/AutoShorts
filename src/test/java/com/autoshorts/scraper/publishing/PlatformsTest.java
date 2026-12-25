package com.autoshorts.scraper.publishing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.autoshorts.scraper.Model.Publication;
import com.autoshorts.scraper.service.TokenSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class PlatformsTest {

    private final MockEnvironment env = new MockEnvironment()
        .withProperty("PUBLISHING_ENABLED", "true")
        .withProperty("TIKTOK_TOKEN", "sample-tiktok")
        .withProperty("INSTAGRAM_TOKEN", "sample-instagram")
        .withProperty("INSTAGRAM_USER_ID", "1234")
        .withProperty("YOUTUBE_TOKEN", "sample-google");
    private final ObjectMapper mapper = new ObjectMapper();
    private final Queue<String> replies = new ArrayDeque<>();
    private final List<HttpRequest> sent = new ArrayList<>();
    private final Platforms platforms = new Platforms(env, mapper, new TokenSource(env, mapper)) {
        @Override
        void prepareReel(Path file, Path dest) throws IOException {
            Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
        }

        @Override
        HttpResponse<String> exchange(HttpRequest request) throws IOException {
            sent.add(request);
            String reply = replies.remove();
            if (reply.equals("offline")) throw new IOException("sensitive URL");
            int status = switch (reply) {
                case "throttle" -> 429;
                case "denied" -> 403;
                case "incomplete" -> 308;
                case "server-error" -> 503;
                default -> 200;
            };
            HttpResponse<String> response = mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(status);
            when(response.body()).thenReturn(reply);
            when(response.headers()).thenReturn(
                HttpHeaders.of(
                    Map.of("Location", List.of("https://www.googleapis.com/upload/session"),
                        "Retry-After", List.of("300")),
                    (k, v) -> true
                )
            );
            return response;
        }
    };
    private final Publication post = new Publication();
    private Path file;

    @BeforeEach
    void setup(@TempDir Path dir) throws IOException {
        file = Files.writeString(dir.resolve("short.mp4"), "12345678");
        post.setTitle("Title");
        post.setCaption("My caption");
        post.setPrivacy("private");
        post.setKids(false);
    }

    @Test
    void verifyVisibilityAndInstagramLinkFromProviderResponses() throws Exception {
        post.setStatus("SUBMITTED");
        post.setPlatform("YouTube");
        post.setRemoteId("abc_123-xyz");
        for (String visibility : List.of("public", "private", "unlisted")) {
            replies.add(mapper.writeValueAsString(Map.of("items", List.of(Map.of("id", post.getRemoteId(),
                "status", Map.of("uploadStatus", "processed", "privacyStatus", visibility))))));
            var receipt = platforms.inspect(post);
            assertEquals(visibility, receipt.state().toLowerCase(Locale.ROOT));
            assertTrue(receipt.link().endsWith(post.getRemoteId()));
        }
        replies.add("{\"items\":[]}");
        assertNull(platforms.inspect(post).link());
        post.setPlatform("Instagram");
        post.setRemoteId("123");
        replies.add("{\"id\":\"123\",\"permalink\":\"https://www.instagram.com/reel/demo/\"}");
        assertEquals("https://www.instagram.com/reel/demo/", platforms.inspect(post).link());
        replies.add("{\"id\":\"123\",\"permalink\":\"https://instagram.com.example.org/reel/demo/\"}");
        assertThrows(IOException.class, () -> platforms.inspect(post));
        assertTrue(sent.stream().allMatch(r -> "GET".equals(r.method())));
    }

    @Test
    void youtubeResumable() throws Exception {
        replies.addAll(List.of("{}", "{\"id\":\"yt\"}"));
        post.setPlatform("YouTube");
        assertEquals("yt", platforms.upload(post, file));
        assertEquals("PUT", sent.get(1).method());
        assertEquals(8, sent.get(1).bodyPublisher().orElseThrow().contentLength());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({ "INSTAGRAM,graph.instagram.com", "UNIFIED,graph.facebook.com" })
    void instagramWaitsForReadyContainer(String login, String host) throws Exception {
        env.setProperty("INSTAGRAM_LOGIN", login);
        replies.addAll(
            List.of(
                "{\"id\":\"ig1\",\"uri\":\"https://rupload.facebook.com/ig-api-upload/ig1\"}",
                "{\"success\":true}",
                "{\"status_code\":\"FINISHED\"}",
                "{\"id\":\"ig2\"}"
            )
        );
        post.setPlatform("Instagram");
        assertEquals("ig2", platforms.upload(post, file));
        for (int index : List.of(0, 2, 3)) assertEquals(host, sent.get(index).uri().getHost());
        assertEquals("rupload.facebook.com", sent.get(1).uri().getHost());
        assertEquals("8", sent.get(1).headers().firstValue("file_size").orElseThrow());
        assertTrue(sent.get(3).uri().getPath().endsWith("/1234/media_publish"));
    }

    @Test
    void directTestNeverHostsOrPublishesAndProcessingErrorsAreRetryable() throws Exception {
        env.setProperty("INSTAGRAM_TEMPORARY_LINK", "true");
        env.setProperty("INSTAGRAM_LOGIN", "UNIFIED");
        post.setPlatform("Instagram");
        String draft = "{\"id\":\"99\",\"uri\":\"https://rupload.facebook.com/ig-api-upload/v25.0/99\"}";
        String ok = "{\"success\":true}";
        replies.addAll(List.of(draft, ok, "{\"status_code\":\"FINISHED\"}"));
        assertEquals("99", platforms.testReel(post, file, false));
        assertEquals(3, sent.size());
        assertEquals("rupload.facebook.com", sent.get(1).uri().getHost());
        assertEquals("OAuth sample-instagram", sent.get(1).headers().firstValue("Authorization").orElseThrow());
        assertEquals("0", sent.get(1).headers().firstValue("offset").orElseThrow());
        env.setProperty("INSTAGRAM_TEMPORARY_LINK", "false");
        assertThrows(Platforms.ProviderFailure.class, () -> platforms.testReel(post, file, true));
        replies.addAll(List.of(draft, ok, "{\"status_code\":\"ERROR\",\"status\":\"private error 2207077\"}"));
        var failure = assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file));
        assertTrue(failure.retryable());
        assertTrue(failure.getMessage().contains("2207077"));
        assertTrue(failure.beforePublish());
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(sent.stream().anyMatch(r -> r.uri().getPath().endsWith("media_publish")));
    }

    @Test
    void instagramReportsStageAndNumericCodesWithoutPrivateDetails() {
        replies.addAll(List.of(
            "{\"id\":\"ig1\",\"uri\":\"https://rupload.facebook.com/ig-api-upload/ig1\"}",
            "{\"error\":{\"code\":190,\"error_subcode\":463,\"message\":\"private response\"}}"
        ));
        post.setPlatform("Instagram");
        var error = assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file));
        assertTrue(error.getMessage().contains("uploading the video"));
        assertTrue(error.getMessage().contains("code 190 · subcode 463"));
        assertFalse(error.getMessage().contains("private response"));
        assertEquals(2, sent.size());
    }

    @Test
    void tiktokRechecksCreatorAndTransfersBytes() throws Exception {
        replies.addAll(
            List.of(
                "{\"data\":{\"creator_username\":\"me\",\"privacy_level_options\":[\"SELF_ONLY\"]}}",
                "{\"data\":{\"upload_url\":\"https://open-upload.tiktokapis.com/upload\",\"publish_id\":\"tt\"}}",
                ""
            )
        );
        post.setCreator("me");
        post.setPlatform("TikTok");
        post.setPrivacy("SELF_ONLY");
        assertEquals("tt", platforms.upload(post, file));
        assertTrue(sent.get(0).uri().getPath().contains("creator_info"));
        assertEquals("bytes 0-7/8", sent.get(2).headers().firstValue("Content-Range").orElseThrow());
        assertFalse(sent.get(2).headers().firstValue("Authorization").isPresent());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"YouTube", "Instagram", "TikTok"})
    void retriesPrePublicationOutagesAndHonorsBackoff(String name) {
        post.setPlatform(name);
        replies.add("throttle");
        var failure = assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file));
        assertTrue(failure.retryable());
        assertEquals(300, failure.retryAfterSeconds());
        replies.add("offline");
        assertTrue(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        replies.add("denied");
        assertFalse(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
    }

    @Test
    void retryTemporaryAuthorizationOutageBeforeUploadingToYoutube() {
        var tokens = mock(TokenSource.class);
        when(tokens.configured("YOUTUBE")).thenReturn(true);
        when(tokens.value(anyString())).thenReturn("");
        when(tokens.get("YOUTUBE")).thenThrow(new TokenSource.RefreshUnavailable("180"));
        var offline = new Platforms(env, mapper, tokens);
        post.setPlatform("YouTube");
        var failure = assertThrows(Platforms.ProviderFailure.class, () -> offline.upload(post, file));
        assertTrue(failure.retryable());
        assertEquals(180, failure.retryAfterSeconds());
    }

    @Test
    void youtubeRecoversLostFinalResponseWithoutDuplicating() throws Exception {
        post.setPlatform("YouTube");
        replies.addAll(List.of("{}", "offline", "{\"id\":\"video123\"}"));
        assertEquals("video123", platforms.upload(post, file));
        assertEquals("bytes */8", sent.get(2).headers().firstValue("Content-Range").orElseThrow());
        assertEquals(0, sent.get(2).bodyPublisher().orElseThrow().contentLength());
        replies.addAll(List.of("{}", "server-error", "incomplete"));
        assertTrue(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        replies.addAll(List.of("{}", "offline", "server-error"));
        assertFalse(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
    }

    @Test
    void instagramCanRecreateFailedDraftButDoesNotRepeatAnAmbiguousPublish() {
        post.setPlatform("Instagram");
        String container = "{\"id\":\"123\",\"uri\":\"https://rupload.facebook.com/ig-api-upload/123\"}";
        String uploaded = "{\"success\":true}";
        replies.addAll(List.of(container, uploaded, "{\"status_code\":\"ERROR\",\"status\":\"private 2207003\"}"));
        var failure = assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file));
        assertTrue(failure.retryable());
        assertTrue(failure.getMessage().contains("2207003"));
        assertFalse(failure.getMessage().contains("private"));
        assertEquals(3, sent.size());
        replies.addAll(List.of(container, uploaded, "{\"status_code\":\"ERROR\"}"));
        assertTrue(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        replies.addAll(List.of(container, uploaded, "{\"status_code\":\"ERROR\",\"status\":\"2207026\"}"));
        assertFalse(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        replies.addAll(List.of(container, uploaded, "{\"status_code\":\"FINISHED\"}", "server-error"));
        assertFalse(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        assertEquals(1, sent.stream().filter(r -> r.uri().getPath().endsWith("/media_publish")).count());
    }

    @Test
    void tiktokChecksLostFinalResponseAndOnlyRepeatsConfirmedTemporaryFailures() throws Exception {
        post.setPlatform("TikTok");
        post.setCreator("me");
        post.setPrivacy("SELF_ONLY");
        String creator = "{\"data\":{\"creator_username\":\"me\",\"privacy_level_options\":[\"SELF_ONLY\"]}}";
        String session = "{\"data\":{\"upload_url\":\"https://open-upload.tiktokapis.com/upload\",\"publish_id\":\"p1\"}}";
        replies.addAll(List.of(creator, session, "offline", "{\"data\":{\"status\":\"PUBLISH_COMPLETE\"}}"));
        assertEquals("p1", platforms.upload(post, file));
        assertTrue(sent.get(3).uri().getPath().endsWith("/status/fetch/"));
        replies.addAll(List.of(creator, session, "offline", "{\"data\":{\"status\":\"FAILED\",\"fail_reason\":\"internal\"}}"));
        assertTrue(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        for (String response : List.of("offline", "{\"data\":{\"status\":\"PROCESSING_UPLOAD\"}}",
            "{\"data\":{\"status\":\"FAILED\",\"fail_reason\":\"spam_risk\"}}")) {
            replies.addAll(List.of(creator, session, "offline", response));
            assertFalse(assertThrows(Platforms.ProviderFailure.class, () -> platforms.upload(post, file)).retryable());
        }
    }

    @Test
    void rejectsWrongHostAndDisabledConnection() {
        assertThrows(IOException.class, () ->
            Platforms.checkedUrl("https://googleapis.com.example.org/path", "googleapis.com")
        );
        env.setProperty("PUBLISHING_ENABLED", "false");
        post.setPlatform("Instagram");
        assertThrows(IOException.class, () -> platforms.upload(post, file));
        assertTrue(sent.isEmpty());
    }
}
