package com.autoshorts.scraper.web;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.autoshorts.scraper.publishing.InstagramGraph;
import com.autoshorts.scraper.publishing.Publisher;
import com.autoshorts.scraper.repository.PublicationRepository;
import com.autoshorts.scraper.service.TokenSource;
import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private final TokenSource tokens;
    private final ObjectMapper mapper;
    private final Environment env;
    private final PublicationRepository posts;
    private final Publisher publisher;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SESSION = "youtube-attempt";
    private static final String SCOPE =
        "https://www.googleapis.com/auth/youtube.upload https://www.googleapis.com/auth/youtube.readonly";

    public AccountController(
        TokenSource tokens,
        ObjectMapper mapper,
        Environment env,
        PublicationRepository posts,
        Publisher publisher
    ) {
        this.tokens = tokens;
        this.mapper = mapper;
        this.env = env;
        this.posts = posts;
        this.publisher = publisher;
    }

    record Connection(String label, boolean saved, boolean configured) {}

    private Connection describe(String key) {
        return new Connection(
            tokens.value(key + "_LABEL"),
            tokens.saved(key),
            tokens.configured(key) &&
                (!key.equals("INSTAGRAM") || tokens.value("INSTAGRAM_USER_ID").matches("[0-9]+"))
        );
    }

    @GetMapping
    public Map<String, Object> status() {
        return Map.of(
            "local",
            tokens.localMode(),
            "enabled",
            env.getProperty("PUBLISHING_ENABLED", Boolean.class, false),
            "temporaryReelLink",
            env.getProperty("INSTAGRAM_TEMPORARY_LINK", Boolean.class, false),
            "elevenLabs",
            Map.of("saved", tokens.saved("ELEVENLABS"), "server", !tokens.serverSpeechKey().isEmpty()),
            "YouTube",
            describe("YOUTUBE"),
            "Instagram",
            describe("INSTAGRAM")
        );
    }

    private void checkLocal(HttpServletRequest request) {
        if (
            !tokens.localMode() ||
            !"127.0.0.1".equals(request.getServerName()) ||
            !"127.0.0.1".equals(request.getRemoteAddr())
        ) throw new IllegalArgumentException("Open the studio directly on 127.0.0.1 to manage accounts.");
    }

    private void update(String key, Map<String, String> credentials) throws IOException {
        synchronized (publisher) {
            if (
                posts.existsByPlatformAndStatusIn(
                    key.equals("YOUTUBE") ? "YouTube" : "Instagram",
                    List.of("SCHEDULED", "SENDING", "IG_TESTING", "IG_READY")
                )
            ) throw new IllegalArgumentException(
                "Cancel scheduled transfers and wait for active uploads before switching accounts."
            );
            tokens.replace(key, credentials);
        }
    }

    private record Attempt(
        String state,
        String verifier,
        String client,
        String secret,
        String redirect,
        Instant expires
    ) {}

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, UTF_8);
    }

    @PostMapping("/youtube")
    public Map<String, String> begin(
        @RequestBody JsonNode credentials,
        HttpServletRequest request
    ) throws GeneralSecurityException {
        checkLocal(request);
        var installed = credentials.path("installed");
        String id = installed.path("client_id").asText("");
        String secret = installed.path("client_secret").asText("");
        if (
            !id.matches("[a-zA-Z0-9_-]{5,180}[.]apps[.]googleusercontent[.]com") ||
            secret.isBlank() ||
            secret.length() > 512
        ) throw new IllegalArgumentException("Choose the Google Desktop app OAuth JSON file.");
        String redirect = "http://127.0.0.1:" + request.getLocalPort() + "/api/accounts/youtube/callback";
        var attempt = new Attempt(random(), random(), id, secret, redirect, Instant.now().plusSeconds(600));
        request.getSession().setAttribute(SESSION, attempt);
        String challenge = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(attempt.verifier().getBytes(UTF_8)));
        return Map.of(
            "url",
            "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&access_type=offline&prompt=consent%20select_account&client_id=" +
                enc(id) +
                "&scope=" +
                enc(SCOPE) +
                "&redirect_uri=" +
                enc(redirect) +
                "&state=" +
                attempt.state() +
                "&code_challenge_method=S256&code_challenge=" +
                challenge
        );
    }

    @GetMapping("/youtube/callback")
    public ResponseEntity<Void> finish(
        @RequestParam(defaultValue = "") String code,
        @RequestParam(defaultValue = "") String state,
        HttpServletRequest request
    ) {
        checkLocal(request);
        var session = request.getSession(false);
        if (
            session == null ||
            !(session.getAttribute(SESSION) instanceof Attempt a) ||
            !a.state().equals(state) ||
            Instant.now().isAfter(a.expires())
        ) return back("expired");
        session.removeAttribute(SESSION);
        if (code.isBlank()) return back("cancelled");
        try {
            String body =
                "grant_type=authorization_code&code=" +
                enc(code) +
                "&client_id=" +
                enc(a.client()) +
                "&client_secret=" +
                enc(a.secret()) +
                "&redirect_uri=" +
                enc(a.redirect()) +
                "&code_verifier=" +
                enc(a.verifier());
            JsonNode grant = send(
                HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
            );
            if (
                !grant.path("scope").asText().contains("youtube.upload") ||
                grant.path("refresh_token").asText("").isBlank()
            ) return back("permissions");
            var channel = send(
                HttpRequest.newBuilder(
                    URI.create("https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true")
                ).header("Authorization", "Bearer " + grant.path("access_token").asText())
            )
                .path("items")
                .path(0);
            String title = channel.path("snippet").path("title").asText("");
            if (title.isBlank()) return back("channel");
            update(
                "YOUTUBE",
                Map.of(
                    "CLIENT_ID",
                    a.client(),
                    "CLIENT_SECRET",
                    a.secret(),
                    "REFRESH_TOKEN",
                    grant.path("refresh_token").asText(),
                    "LABEL",
                    title,
                    "CHANNEL_ID",
                    channel.path("id").asText()
                )
            );
            return back("connected");
        } catch (Exception e) {
            return back("failed");
        }
    }

    private ResponseEntity<Void> back(String status) {
        return ResponseEntity.status(303)
            .location(URI.create("/#accounts/" + status))
            .header("Referrer-Policy", "no-referrer")
            .build();
    }

    JsonNode send(HttpRequest.Builder request) throws IOException, InterruptedException {
        var response = http.send(
            request.timeout(Duration.ofSeconds(20)).build(),
            HttpResponse.BodyHandlers.ofString()
        );
        if (response.statusCode() != 200) throw new IOException("Provider rejected the connection.");
        return mapper.readTree(response.body());
    }

    @PutMapping("/elevenlabs")
    public void saveSpeechKey(@RequestBody JsonNode data, HttpServletRequest request) throws IOException {
        checkLocal(request);
        if (!tokens.serverSpeechKey().isEmpty())
            throw new IllegalArgumentException("ElevenLabs is configured on the server.");
        String key = data.path("key").asText("").strip();
        if (!key.matches("[A-Za-z0-9_-]{16,512}"))
            throw new IllegalArgumentException("Enter an ElevenLabs API key.");
        tokens.replace("ELEVENLABS", Map.of("API_KEY", key));
    }

    // Read subscription totals only on demand. A speech-only key can still narrate.
    @PostMapping("/elevenlabs/usage")
    public Map<String, Object> usage() {
        String key = tokens.elevenLabsKey();
        if (key.isEmpty()) throw new IllegalArgumentException("Configure ElevenLabs first.");
        try {
            var data = send(HttpRequest.newBuilder(URI.create("https://api.elevenlabs.io/v1/user/subscription"))
                .header("xi-api-key", key).GET());
            if (data == null || !data.path("tier").isTextual() || !data.path("character_count").isIntegralNumber()
                || !data.path("character_limit").isIntegralNumber()) throw new IOException();
            return Map.of("tier", data.get("tier").asText(), "used", data.get("character_count").asLong(),
                "limit", data.get("character_limit").asLong());
        } catch (IOException | IllegalArgumentException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Could not read the plan. Check your connection, API key and User read permission. Speech-only keys can still narrate.");
        }
    }

    @PostMapping("/instagram")
    public void instagram(@RequestBody JsonNode data, HttpServletRequest request) throws IOException {
        checkLocal(request);
        String token = data.path("token").asText("").strip();
        if (
            token.isEmpty() || token.length() > 8192 || token.chars().anyMatch(c -> c < 33 || c > 126)
        ) throw new IllegalArgumentException("Enter the Instagram access token from your Meta app.");
        String accountId = data.path("accountId").asText("").strip();
        InstagramGraph graph = accountId.isEmpty() ? InstagramGraph.INSTAGRAM : InstagramGraph.UNIFIED;
        URI endpoint = graph.profile(env, accountId);
        JsonNode profile;
        try {
            profile = send(HttpRequest.newBuilder(endpoint).header("Authorization", "Bearer " + token));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalArgumentException(
                "Could not verify the Instagram profile. Check the token, account ID and profile permission."
            );
        }
        if (profile == null || profile.has("error")) throw new IllegalArgumentException(
            "Instagram could not verify this account."
        );
        String id = profile.path(graph == InstagramGraph.UNIFIED ? "id" : "user_id").asText("");
        String name = profile.path("username").asText("");
        if (graph == InstagramGraph.UNIFIED && !accountId.equals(id)) throw new IllegalArgumentException(
            "Meta returned a different Instagram account ID."
        );
        if (!id.matches("[0-9]+") || name.isBlank()) throw new IllegalArgumentException(
            "Instagram did not return a professional account."
        );
        if (
            !name.equalsIgnoreCase(data.path("username").asText("").strip().replaceFirst("^@", ""))
        ) throw new IllegalArgumentException("The token belongs to a different Instagram username.");
        update("INSTAGRAM", Map.of("USER_ID", id, "TOKEN", token, "LABEL", "@" + name, "LOGIN", graph.name()));
    }

    @DeleteMapping("/{provider}")
    public void remove(@PathVariable String provider, HttpServletRequest request) throws IOException {
        checkLocal(request);
        if ("elevenlabs".equalsIgnoreCase(provider)) tokens.replace("ELEVENLABS", Map.of());
        else update(provider.toUpperCase(Locale.ROOT), Map.of());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException e) {
        return Map.of("message", e.getMessage());
    }
}
