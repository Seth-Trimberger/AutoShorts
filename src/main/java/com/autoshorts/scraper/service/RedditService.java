package com.autoshorts.scraper.service;

import com.autoshorts.scraper.Model.Story;
import com.autoshorts.scraper.config.AutoShortsProperties;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

@Service
public class RedditService {

    private static final Logger log = LoggerFactory.getLogger(RedditService.class);
    private RedditApi api;
    @org.springframework.beans.factory.annotation.Autowired
    public void setApi(RedditApi api) { this.api=api; }

    private final AutoShortsProperties properties;

    public RedditService(AutoShortsProperties properties) {
        this.properties = properties;
    }

    public Story scrapeStoryFromUrl(String url){
        return api.fetch(url);
    }

    // Retained for diagnosing previously saved HTML responses offline.
    Document parseResponse(Connection.Response response, long elapsedMs) throws IOException {
        byte[] body = response.bodyAsBytes();
        log.info("REDDIT RESPONSE status={} contentType={} charset={} bytes={} elapsedMs={} finalUrl={}",
                response.statusCode(), response.contentType(), response.charset(), body.length,
                elapsedMs, logValue(response.url().toString()));
        saveHtml(body);

        Document doc = response.parse();
        int titleMatches = doc.select("h1").size();
        int primaryBodyMatches = doc.select("div[id$='-post-rtjson-content']").size();
        int fallbackBodyMatches = doc.select("div[slot='text-body']").size();
        log.info("REDDIT HTML pageTitle=\"{}\" visibleChars={} h1={} bodyById={} bodyBySlot={} "
                        + "bodyByIdAnyTag={} bodyBySlotAnyTag={} postElements={} scripts={} embeddedJson={}",
                logValue(doc.title()), doc.text().length(), titleMatches, primaryBodyMatches,
                fallbackBodyMatches, doc.select("[id$='-post-rtjson-content']").size(),
                doc.select("[slot='text-body']").size(), doc.select("shreddit-post").size(),
                doc.select("script").size(),
                doc.select("script[type='application/json'], script[type='application/ld+json']").size());

        String text = (doc.title() + " " + doc.text()).toLowerCase(Locale.ROOT);
        boolean javascriptChallengeForm = !doc.select(
                "form input[name='js_challenge'], form input[name='jsc_token']").isEmpty();
        boolean accessCheckHint = text.contains("you've been blocked")
                || text.contains("blocked by network security") || text.contains("verify you are human")
                || text.contains("checking your browser") || text.contains("captcha");
        boolean javascriptHint = text.contains("enable javascript") || text.contains("javascript is required");
        log.info("REDDIT HINTS accessCheckText={} javascriptRequiredText={} javascriptChallengeForm={}",
                accessCheckHint, javascriptHint, javascriptChallengeForm);
        if (javascriptChallengeForm) {
            log.warn("REDDIT CHALLENGE response contains a JavaScript challenge form instead of a normal post. "
                    + "Jsoup does not execute page scripts, so this response cannot supply the story text.");
        }

        if (titleMatches == 0 || primaryBodyMatches + fallbackBodyMatches == 0) {
            log.warn("REDDIT SELECTORS missing expected title/body. Inspect the saved HTML for changed markup, "
                    + "embedded post data, JavaScript loading, or an access-check page; "
                    + "missing matches alone do not establish the cause.");
        }

        if (response.statusCode() >= 400) {
            throw new HttpStatusException(response.statusMessage(), response.statusCode(), response.url().toString());
        }
        return doc;
    }

    private void saveHtml(byte[] body) {
        if (!properties.getScraping().isSaveHtml()) {
            log.debug("REDDIT SNAPSHOT disabled; enable with --autoshorts.scraping.save-html=true");
            return;
        }
        try {
            Path directory = Path.of(properties.getScraping().getDiagnosticsDir());
            Files.createDirectories(directory);
            Path file = Files.createTempFile(directory, "reddit-response-", ".html");
            Files.write(file, body);
            log.info("REDDIT SNAPSHOT path={}", file.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            log.warn("REDDIT SNAPSHOT could not save HTML: {}", logValue(e.getMessage()));
        }
    }

    private String logValue(String value) {
        if (value == null) {
            return "unknown";
        }
        String singleLine = value.replaceAll("\\s+", " ");
        return singleLine.length() > 300 ? singleLine.substring(0, 300) + "..." : singleLine;
    }

}
