package com.autoshorts.scraper.publishing;

import java.net.URI;
import org.springframework.core.env.Environment;

public enum InstagramGraph {
    INSTAGRAM("https://graph.instagram.com/"),
    UNIFIED("https://graph.facebook.com/");

    private final String host;

    InstagramGraph(String host) {
        this.host = host;
    }

    public String base(Environment env) {
        String version = env.getProperty("INSTAGRAM_VERSION", "v25.0");
        if (!version.matches("v[0-9]+[.][0-9]+")) throw new IllegalArgumentException("Invalid Instagram API version.");
        return host + version + "/";
    }

    public URI profile(Environment env, String accountId) {
        // In Unified Login, /me identifies a system user, not the selected Instagram account.
        if (this == INSTAGRAM) return URI.create(base(env) + "me?fields=user_id,username");
        if (!accountId.matches("[0-9]{1,30}")) throw new IllegalArgumentException(
            "Enter the numeric Instagram account ID shown beside your username in Meta."
        );
        return URI.create(base(env) + accountId + "?fields=id,username");
    }
}
