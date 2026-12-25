package com.autoshorts.scraper.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class TokenSource {

    private record Token(String value, Instant expires) {}

    public static final class RefreshUnavailable extends IllegalStateException {
        private final String retryAfter;

        public RefreshUnavailable(String retryAfter) {
            super("Authorization service temporarily unavailable");
            this.retryAfter = retryAfter;
        }

        public String retryAfter() { return retryAfter; }
    }

    private final Map<String, Token> cache = new HashMap<>();
    private final Environment env;
    private final ObjectMapper json;

    private final Path file;
    private final Properties local = new Properties();

    public TokenSource(Environment env, ObjectMapper json) {
        this.env = env;
        this.json = json;
        this.file =
            env.acceptsProfiles(org.springframework.core.env.Profiles.of("studio")) &&
            "127.0.0.1".equals(env.getProperty("server.address"))
                ? Path.of(env.getProperty("autoshorts.account-file", "output/studio/private/accounts.properties"))
                : null;
        if (file != null && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try (var in = Files.newInputStream(file)) {
                local.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Unable to read local account configuration.");
            }
        }
    }

    public boolean localMode() {
        return file != null;
    }

    public synchronized String value(String key) {
        return local.getProperty(key, env.getProperty(key, ""));
    }

    // Studio can supply a key at runtime. Server configuration always takes precedence.
    public String serverSpeechKey() {
        return env.getProperty("autoshorts.tts.elevenlabs-key", "").strip();
    }

    public synchronized String elevenLabsKey() {
        String server = serverSpeechKey();
        return server.isEmpty() ? local.getProperty("ELEVENLABS_API_KEY", "") : server;
    }

    public synchronized boolean saved(String provider) {
        if (provider.equals("ELEVENLABS")) return local.containsKey("ELEVENLABS_API_KEY");
        return local.containsKey(provider + "_LABEL");
    }

    public synchronized void replace(String provider, Map<String, String> entries) throws IOException {
        if (file == null || !Set.of("YOUTUBE", "INSTAGRAM", "ELEVENLABS").contains(provider)) throw new IllegalArgumentException(
            "Use the local studio profile to manage connections."
        );
        Properties next = new Properties();
        next.putAll(local);
        next.keySet().removeIf(k -> k.toString().startsWith(provider + "_"));
        entries.forEach((key, v) -> next.setProperty(provider + "_" + key, v));
        Files.createDirectories(
            file.getParent(),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        );
        Path tmp = Files.createTempFile(
            file.getParent(),
            "account-",
            ".tmp",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        );
        try {
            try (var out = Files.newOutputStream(tmp)) {
                next.store(out, "Private AutoShorts credentials");
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        local.clear();
        local.putAll(next);
        cache.remove(provider);
    }

    public synchronized boolean configured(String provider) {
        return refreshable(provider) || !value(provider + "_TOKEN").isBlank();
    }

    private boolean refreshable(String provider) {
        return (
            Set.of("REDDIT", "YOUTUBE").contains(provider) &&
            List.of("_REFRESH_TOKEN", "_CLIENT_ID", "_CLIENT_SECRET")
                .stream()
                .allMatch(s -> !value(provider + s).isBlank())
        );
    }

    public synchronized String get(String provider) {
        if (!refreshable(provider)) return value(provider + "_TOKEN");
        Token token = cache.get(provider);
        if (token != null && token.expires().isAfter(Instant.now().plusSeconds(90))) return token.value();
        boolean reddit = provider.equals("REDDIT");
        String id = value(provider + "_CLIENT_ID");
        String secret = value(provider + "_CLIENT_SECRET");
        String body =
            "grant_type=refresh_token&refresh_token=" +
            URLEncoder.encode(value(provider + "_REFRESH_TOKEN"), UTF_8);
        var req = HttpRequest.newBuilder(
            URI.create(
                reddit ? "https://www.reddit.com/api/v1/access_token" : "https://oauth2.googleapis.com/token"
            )
        )
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/x-www-form-urlencoded");
        if (reddit) req.header(
            "Authorization",
            "Basic " + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes(UTF_8))
        ).header("User-Agent", env.getRequiredProperty("REDDIT_USER_AGENT"));
        else body +=
            "&client_id=" + URLEncoder.encode(id, UTF_8) + "&client_secret=" + URLEncoder.encode(secret, UTF_8);
        try {
            var response = HttpClient.newHttpClient().send(
                req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString()
            );
            if (!reddit && (response.statusCode() == 429 || response.statusCode() / 100 == 5)) {
                throw new RefreshUnavailable(response.headers().firstValue("Retry-After").orElse(""));
            }
            if (response.statusCode() == 200) {
                var data = json.readTree(response.body());
                String value = data.path("access_token").asText("");
                if (!value.isBlank()) {
                    cache.put(
                        provider,
                        new Token(value, Instant.now().plusSeconds(data.path("expires_in").asLong(3600)))
                    );
                    return value;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException ignored) {
            if (!reddit) throw new RefreshUnavailable("");
        }
        throw new IllegalStateException(provider + " token refresh failed. Verify provider authorization.");
    }
}
