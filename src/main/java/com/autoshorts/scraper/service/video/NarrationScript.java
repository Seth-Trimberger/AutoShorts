package com.autoshorts.scraper.service.video;

import java.util.regex.Pattern;

public final class NarrationScript {
    private NarrationScript() {}

    private static final Pattern END = Pattern.compile("[.?!…][’'”\")\\]]*$");

    public static String build(String title, String body) {
        String original = title.strip();
        String opening = original
            .replaceFirst("(?i)^AITAH?\\b", "Am I in the wrong")
            .replaceFirst("(?i)^WIBTAH?\\b", "Would I be in the wrong")
            .replaceFirst("(?i)^AIO\\b", "Am I overreacting");
        if (!END.matcher(opening).find()) opening += opening.equals(original) ? "." : "?";
        return opening + " " + body.strip();
    }
}
