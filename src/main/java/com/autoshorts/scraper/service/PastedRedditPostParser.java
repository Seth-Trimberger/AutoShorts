package com.autoshorts.scraper.service;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PastedRedditPostParser {
    private static final Pattern PAGE_TITLE = Pattern.compile("(.+) : r/[A-Za-z0-9_]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern COUNT = Pattern.compile("[+−-]?\\d+(?:[.,]\\d+)*[kKmMbB]?");
    private static final Pattern COMMENT_CONTROL = Pattern.compile(
            "Go to comments|(?:" + COUNT.pattern() + ") comments?", Pattern.CASE_INSENSITIVE);

    private PastedRedditPostParser() {
    }

    static ParsedPost parseForImport(String pastedText) {
        String text = pastedText.strip();
        int newline = text.indexOf('\n');
        String firstLine = newline < 0 ? text : text.substring(0, newline).strip();
        if (firstLine.equals("Skip to main content") || PAGE_TITLE.matcher(label(firstLine)).matches()) {
            return parse(text);
        }
        if (newline < 0) {
            throw new IllegalArgumentException("Paste the full Reddit page or a title followed by a story body.");
        }
        return new ParsedPost(firstLine, text.substring(newline + 1).strip());
    }

    public static ParsedPost parse(String pastedText) {
        List<String> lines = pastedText.lines().toList();
        List<String> labels = lines.stream().map(PastedRedditPostParser::label).toList();

        int header = nextNonblank(labels, 0);
        if (header < labels.size() && labels.get(header).equals("Skip to main content")) {
            header = nextNonblank(labels, header + 1);
        }
        if (header == labels.size()) {
            throw new IllegalArgumentException("Paste the text from a Reddit post page.");
        }
        Matcher pageTitle = PAGE_TITLE.matcher(labels.get(header));
        if (!pageTitle.matches()) {
            throw new IllegalArgumentException("Could not find the Reddit page title. Copy the whole post page.");
        }
        String title = pageTitle.group(1);

        int footer = findPostFooter(labels, header + 1);
        if (footer == -1) {
            throw new IllegalArgumentException("Could not find the post's vote and comment controls. Copy the whole post page.");
        }
        int heading = labels.subList(header + 1, footer).indexOf(title);
        if (heading == -1) {
            throw new IllegalArgumentException("Could not find the post heading below the Reddit page title.");
        }
        heading += header + 1;

        int bodyStart = nextNonblank(labels, heading + 1);
        // Plain text does not identify arbitrary flair. Skip only the label seen in this format.
        if (bodyStart < footer && labels.get(bodyStart).equals("Getting started 🌱")) {
            bodyStart = nextNonblank(labels, bodyStart + 1);
        }
        if (bodyStart >= footer) {
            throw new IllegalArgumentException("This post has no text body to preview.");
        }
        String body = String.join("\n", lines.subList(bodyStart, footer)).strip();
        return new ParsedPost(lines.get(heading).strip(), body);
    }

    private static int findPostFooter(List<String> labels, int start) {
        for (int i = start; i < labels.size(); i++) {
            if (!labels.get(i).equals("Upvote")) {
                continue;
            }
            int downvote = afterOptionalCount(labels, i + 1);
            if (downvote == labels.size() || !labels.get(downvote).equals("Downvote")) {
                continue;
            }
            int comments = afterOptionalCount(labels, downvote + 1);
            if (comments < labels.size() && COMMENT_CONTROL.matcher(labels.get(comments)).matches()) {
                return i;
            }
        }
        return -1;
    }

    private static int afterOptionalCount(List<String> labels, int start) {
        int next = nextNonblank(labels, start);
        if (next < labels.size() && COUNT.matcher(labels.get(next)).matches()) {
            return nextNonblank(labels, next + 1);
        }
        return next;
    }

    private static int nextNonblank(List<String> labels, int start) {
        while (start < labels.size() && labels.get(start).isEmpty()) {
            start++;
        }
        return start;
    }

    private static String label(String line) {
        return WHITESPACE.matcher(line).replaceAll(" ").strip();
    }

    public record ParsedPost(String title, String body) {
    }
}
