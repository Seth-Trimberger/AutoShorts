package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.Story;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

@Service
public class RedditApi {

    private static final Pattern POST = Pattern.compile(
        "(?i)https://(?:(?:(?:www|old|new|m)\\.)?reddit\\.com/(?:r/\\w+/)?comments/|redd\\.it/)([a-z0-9]{3,16})(?:[/?#].*)?"
    );
    private final Environment env;
    private final TokenSource tokens;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public RedditApi(Environment env, ObjectMapper json, TokenSource tokens) {
        this.tokens = tokens;
        this.env = env;
        this.json = json;
    }

    public static String canonical(String url) {
        var m = POST.matcher(url == null ? "" : url.strip());
        if (!m.matches()) throw new IllegalArgumentException(
            "Enter an HTTPS Reddit post permalink containing /comments/ or a redd.it ID."
        );
        return "https://www.reddit.com/comments/" + m.group(1).toLowerCase(Locale.ROOT) + "/";
    }

    public boolean ready() {
        return env.getProperty("REDDIT_IMPORTS_ENABLED", Boolean.class, false) &&
            tokens.configured("REDDIT") && !env.getProperty("REDDIT_USER_AGENT", "").isBlank();
    }

    private JsonNode listing(String path) {
        if (!ready()) throw new IllegalStateException(
            "URL imports are off. Paste the post title and story text."
        );
        var request = HttpRequest.newBuilder(URI.create("https://oauth.reddit.com/" + path + "&raw_json=1"))
            .header("User-Agent", env.getRequiredProperty("REDDIT_USER_AGENT"))
            .header("Authorization", "Bearer " + tokens.get("REDDIT"))
            .timeout(Duration.ofSeconds(20))
            .build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException(
                "Reddit returned HTTP " + response.statusCode() + ". Check access and rate limits."
            );
            var children = json.readTree(response.body()).path("data").path("children");
            if (!children.isArray()) throw new IllegalStateException(
                "Unexpected Reddit response. Paste the story instead."
            );
            return children;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Reddit API unavailable or returned a non-JSON response.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Import interrupted.");
        }
    }

    public Story fetch(String url) {
        String id = canonical(url).split("/")[4];
        return parse(
            listing("api/info?id=t3_" + id)
                .path(0)
                .path("data"),
            id
        );
    }

    static Story parse(JsonNode post, String id) {
        String title = post.path("title").asText("").strip();
        String body = post.path("selftext").asText("").strip();
        if (
            !id.equals(post.path("id").asText()) ||
            title.isBlank() ||
            body.isBlank() ||
            title.length() > 255 ||
            List.of("[removed]", "[deleted]").contains(body)
        ) throw new IllegalStateException("Reddit returned no usable text post. Try pasting the story.");
        Story s = new Story();
        s.setRedditId(id);
        s.setTitle(title);
        s.setContent(body);
        return s;
    }

    public List<String> discover(String community) {
        if (!community.matches("\\w{2,21}")) throw new IllegalArgumentException("Invalid subreddit name.");
        List<String> urls = new ArrayList<>();
        for (var child : listing("r/" + community + "/hot?limit=15")) {
            var post = child.path("data");
            if (
                post.path("is_self").asBoolean() &&
                !post.path("stickied").asBoolean() &&
                !post.path("over_18").asBoolean() &&
                post.path("selftext").asText().length() > 400
            ) urls.add(canonical("https://redd.it/" + post.path("id").asText()));
        }
        return urls;
    }
}
