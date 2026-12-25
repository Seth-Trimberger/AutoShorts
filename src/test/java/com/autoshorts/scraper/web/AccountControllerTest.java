package com.autoshorts.scraper.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.autoshorts.scraper.publishing.Publisher;
import com.autoshorts.scraper.repository.PublicationRepository;
import com.autoshorts.scraper.service.TokenSource;
import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.service.video.VoiceResolver;
import com.fasterxml.jackson.databind.*;
import java.net.http.HttpRequest;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

class AccountControllerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final MockEnvironment env = new MockEnvironment();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final Queue<JsonNode> responses = new ArrayDeque<>();
    private HttpRequest profileRequest;
    private AccountController accounts;
    private TokenSource source;

    @TempDir
    Path dir;

    @BeforeEach
    void setup() {
        env.setActiveProfiles("studio");
        env.setProperty("server.address", "127.0.0.1");
        env.setProperty("autoshorts.account-file", dir.resolve("auth").toString());
        request.setServerName("127.0.0.1");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalPort(8080);
        source = new TokenSource(env, json);
        accounts = new AccountController(
            source,
            json,
            env,
            mock(PublicationRepository.class),
            mock(Publisher.class)
        ) {
            @Override
            JsonNode send(HttpRequest.Builder req) {
                profileRequest = req.build();
                return responses.remove();
            }
        };
    }

    @Test
    void youtubeRejectsWrongStateAndDoesNotExposeTokens() throws Exception {
        var input = json.valueToTree(
            Map.of(
                "installed",
                Map.of("client_id", "oauth-test.apps.googleusercontent.com", "client_secret", "secret-value")
            )
        );
        var url = accounts.begin(input, request).get("url");
        assertTrue(url.contains("code_challenge_method=S256"));
        assertFalse(url.contains("secret-value"));
        assertTrue(
            accounts.finish("code", "bad-state", request).getHeaders().getLocation().toString().endsWith("expired")
        );
        assertFalse(source.configured("YOUTUBE"));
        responses.add(
            json.valueToTree(
                Map.of(
                    "refresh_token",
                    "sample-refresh",
                    "access_token",
                    "sample-grant",
                    "scope",
                    "https://www.googleapis.com/auth/youtube.upload"
                )
            )
        );
        responses.add(json.readTree("{\"items\":[{\"id\":\"ch\",\"snippet\":{\"title\":\"Channel\"}}]}"));
        var state = url.split("&state=")[1].split("&")[0];
        assertTrue(
            accounts.finish("code", state, request).getHeaders().getLocation().toString().endsWith("connected")
        );
        assertTrue(
            accounts.finish("code", state, request).getHeaders().getLocation().toString().endsWith("expired")
        );
        assertTrue(new TokenSource(env, json).configured("YOUTUBE"));
        assertEquals(
            "rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("auth")))
        );
        assertFalse(json.writeValueAsString(accounts.status()).contains("sample-refresh"));
    }

    @Test
    void unifiedLoginVerifiesTheSelectedAssetAndPreservesYouTube() throws Exception {
        source.replace("YOUTUBE", Map.of("LABEL", "Channel", "TOKEN", "yt-test"));
        var input = json.createObjectNode().put("username", "@Sample").put("token", "ig-test");
        input.put("accountId", "123?fields=other");
        assertThrows(IllegalArgumentException.class, () -> accounts.instagram(input, request));
        assertNull(profileRequest);
        input.put("accountId", "123");
        responses.add(json.readTree("{\"username\":\"sample\",\"id\":\"456\"}"));
        assertThrows(IllegalArgumentException.class, () -> accounts.instagram(input, request));
        responses.add(json.readTree("{\"username\":\"wrong\",\"id\":\"123\"}"));
        assertThrows(IllegalArgumentException.class, () -> accounts.instagram(input, request));
        assertFalse(source.configured("INSTAGRAM"));
        responses.add(json.readTree("{\"username\":\"sample\",\"id\":\"123\"}"));
        accounts.instagram(input, request);
        assertEquals("https://graph.facebook.com/v25.0/123?fields=id,username", profileRequest.uri().toString());
        assertEquals("Bearer ig-test", profileRequest.headers().firstValue("Authorization").orElseThrow());
        var saved = new TokenSource(env, json);
        assertEquals("UNIFIED", saved.value("INSTAGRAM_LOGIN"));
        assertEquals("@sample", saved.value("INSTAGRAM_LABEL"));
        assertEquals("yt-test", saved.value("YOUTUBE_TOKEN"));
        assertFalse(json.writeValueAsString(accounts.status()).contains("ig-test"));
        assertEquals(false, accounts.status().get("enabled"));
    }

    @Test
    void instagramChecksTheExpectedUserAndCanDisconnect() throws Exception {
        var input = json.valueToTree(Map.of("token", "demo-token", "username", "@sample"));
        responses.add(json.valueToTree(Map.of("username", "wrong", "user_id", "101")));
        assertThrows(IllegalArgumentException.class, () -> accounts.instagram(input, request));
        assertFalse(source.configured("INSTAGRAM"));
        responses.add(json.valueToTree(Map.of("username", "sample", "user_id", "123")));
        accounts.instagram(input, request);
        assertEquals("https://graph.instagram.com/v25.0/me?fields=user_id,username", profileRequest.uri().toString());
        assertEquals("123", source.value("INSTAGRAM_USER_ID"));
        assertFalse(json.writeValueAsString(accounts.status()).contains("demo-token"));
        accounts.remove("Instagram", request);
        assertFalse(source.configured("INSTAGRAM"));
        request.setRemoteAddr("192.0.2.1");
        assertThrows(IllegalArgumentException.class, () -> accounts.instagram(input, request));
    }

    @Test
    void localKeyEnablesVoicesImmediatelyAndPlanCheckDoesNotSynthesize() throws Exception {
        String key = "sk_test_only_0123456789";
        var input = json.createObjectNode().put("key", key);
        var voices = new VoiceResolver(new AutoShortsProperties(), source, "eGSd0uV8dNQnZuEEX9lu");
        assertThrows(IllegalArgumentException.class, () -> voices.require("eleven:jade"));
        request.setRemoteAddr("10.1.2.3");
        assertThrows(IllegalArgumentException.class, () -> accounts.saveSpeechKey(input, request));
        request.setRemoteAddr("127.0.0.1");
        assertThrows(IllegalArgumentException.class, () -> accounts.saveSpeechKey(json.createObjectNode(), request));
        accounts.saveSpeechKey(input, request);
        assertTrue(voices.require("eleven:jade").paid());
        assertEquals("en-US-AndrewMultilingualNeural", voices.resolveVoice(""));
        assertEquals(key, new TokenSource(env, json).elevenLabsKey());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("auth"))));
        assertFalse(json.writeValueAsString(accounts.status()).contains(key));
        assertNull(profileRequest);
        responses.add(json.valueToTree(Map.of("tier", "starter", "character_count", 50, "character_limit", 1000, "private", key)));
        assertEquals(Map.of("tier", "starter", "used", 50L, "limit", 1000L), accounts.usage());
        assertEquals("GET", profileRequest.method());
        assertEquals("https://api.elevenlabs.io/v1/user/subscription", profileRequest.uri().toString());
        assertEquals(key, profileRequest.headers().firstValue("xi-api-key").orElseThrow());
        responses.add(json.createObjectNode().put("error", key));
        assertFalse(assertThrows(IllegalArgumentException.class, accounts::usage).getMessage().contains(key));
        accounts.remove("elevenlabs", request);
        assertThrows(IllegalArgumentException.class, () -> voices.require("eleven:jade"));
        assertTrue(new TokenSource(env, json).elevenLabsKey().isEmpty());
        env.setProperty("autoshorts.tts.elevenlabs-key", "server-key");
        assertThrows(IllegalArgumentException.class, () -> accounts.saveSpeechKey(input, request));
        assertEquals("server-key", source.elevenLabsKey());
    }
}
