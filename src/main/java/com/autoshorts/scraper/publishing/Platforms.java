package com.autoshorts.scraper.publishing;

import static java.net.http.HttpRequest.BodyPublishers.*;

import com.autoshorts.scraper.Model.Publication;
import com.autoshorts.scraper.service.TokenSource;
import com.autoshorts.scraper.service.video.MediaProbe;
import com.autoshorts.scraper.util.ProcessRunner;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

@Service
public class Platforms {

    private static final String TIKTOK = "https://open.tiktokapis.com/v2/post/publish/";
    private final Environment env;
    private final TokenSource tokens;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public Platforms(Environment env, ObjectMapper json, TokenSource tokens) {
        this.tokens = tokens;
        this.env = env;
        this.json = json;
    }

    public Map<String, Boolean> connections() {
        boolean enabled = env.getProperty("PUBLISHING_ENABLED", Boolean.class, false);
        return Map.of(
            "YouTube",
            enabled && tokens.configured("YOUTUBE"),
            "Instagram",
            enabled && has("INSTAGRAM_TOKEN") && value("INSTAGRAM_USER_ID").matches("[0-9]+"),
            "TikTok",
            enabled && has("TIKTOK_TOKEN")
        );
    }

    public String accountLabel(String platform) {
        String label = value(platform.toUpperCase(Locale.ROOT) + "_LABEL");
        return label.isBlank() ? null : label;
    }

    // Never persist access tokens or resumable upload URLs in the queue.
    public String accountId(String platform) {
        String id = switch (platform) {
            case "YouTube" -> value("YOUTUBE_CHANNEL_ID");
            case "Instagram" -> value("INSTAGRAM_USER_ID");
            default -> "";
        };
        return id.isBlank() ? accountLabel(platform) : id;
    }

    private String value(String key) {
        return tokens.value(key);
    }

    private boolean has(String key) {
        return !value(key).isBlank();
    }

    public String upload(Publication p, Path file) throws Exception {
        if (!connections().getOrDefault(p.getPlatform(), false)) throw new IOException("Disabled");
        return switch (p.getPlatform()) {
            case "YouTube" -> youtube(p, file);
            case "Instagram" -> uploadReel(p, file);
            case "TikTok" -> tiktok(p, file);
            default -> throw new IllegalArgumentException("Unknown destination");
        };
    }

    private HttpRequest.Builder request(String url, String token) {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(8));
        if (token != null) builder.header(
            "Authorization",
            "Bearer " + ("YOUTUBE_TOKEN".equals(token) ? tokens.get("YOUTUBE") : value(token))
        );
        return builder;
    }

    // Only controlled text and numeric diagnostics may reach publishing history.
    public static final class ProviderFailure extends IOException {
        private final boolean retryable;
        private final long retryAfter;
        private final int http;
        private final boolean beforePublish;

        private ProviderFailure(String message) {
            this(message, false, 0, 0);
        }

        private ProviderFailure(String message, boolean retryable, long retryAfter, int http) {
            this(message, retryable, retryAfter, http, false);
        }

        private ProviderFailure(String message, boolean retryable, long retryAfter, int http, boolean beforePublish) {
            super(message);
            this.beforePublish = beforePublish;
            this.retryable = retryable;
            this.retryAfter = retryAfter;
            this.http = http;
        }

        public boolean retryable() { return retryable; }
        boolean beforePublish() { return beforePublish; }
        public long retryAfterSeconds() { return retryAfter; }
    }

    private static ProviderFailure temporary(String message) {
        return new ProviderFailure(message, true, 0, 0);
    }

    private static long retryAfter(String header) {
        String value = header.strip();
        if (value.matches("[0-9]{1,9}")) return Long.parseLong(value);
        try {
            Instant when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0, Duration.between(Instant.now(), when).getSeconds() + 1);
        } catch (DateTimeException ignored) {
            return 0;
        }
    }

    private ProviderFailure rejected(String description, JsonNode body, int http, long delay) {
        boolean transientError = http == 408 || http == 429 || http == 500 || http == 502 || http == 503 || http == 504;
        if (body != null) {
            var debug = body.path("debug_info");
            if ("ProcessingFailedError".equals(debug.path("type").asText())) {
                description += " · Meta could not process the upload";
            }
            JsonNode error = body.path("error");
            if (error.path("code").isIntegralNumber()) description += " · code " + error.path("code").asLong();
            if (error.path("error_subcode").isIntegralNumber()) description += " · subcode " + error.path("error_subcode").asLong();
            transientError |= error.path("is_transient").asBoolean() || debug.path("retriable").asBoolean()
                || Set.of("internal_error", "rate_limit_exceeded").contains(error.path("code").asText());
            if (http == 401 || http == 403 || error.path("code").asInt() == 190 ||
                (debug.has("retriable") && !debug.path("retriable").asBoolean())) transientError = false;
        }
        return new ProviderFailure(description, transientError, delay, http);
    }

    HttpResponse<String> exchange(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> send(HttpRequest.Builder b) throws IOException, InterruptedException {
        HttpResponse<String> response;
        try {
            response = exchange(b.build());
        } catch (IOException network) {
            throw temporary("Could not reach the platform");
        }
        int http = response.statusCode();
        if (http / 100 != 2) {
            JsonNode body = null;
            try {
                body = json.readTree(response.body());
            } catch (IOException ignored) {
                // Some providers return plain text or HTML.
            }
            throw rejected("HTTP " + http, body, http, retryAfter(response.headers().firstValue("Retry-After").orElse("")));
        }
        return response;
    }

    private JsonNode result(HttpRequest.Builder b) throws Exception {
        var node = json.readTree(send(b).body());
        if (
            node == null || (node.has("error") && !"ok".equals(node.path("error").path("code").asText()))
        ) throw rejected("Request rejected", node, 0, 0);
        return node;
    }

    private String required(JsonNode data, String key) throws IOException {
        String value = data.path(key).asText("");
        if (value.isBlank()) throw new IOException("Provider response missing " + key);
        return value;
    }

    private HttpRequest.Builder post(String url, String token, Object data) throws IOException {
        return request(url, token)
            .header("Content-Type", "application/json; charset=UTF-8")
            .POST(ofByteArray(json.writeValueAsBytes(data)));
    }

    static String checkedUrl(String raw, String... domains) throws IOException {
        URI u = URI.create(raw);
        if (
            "https".equals(u.getScheme()) && u.getHost() != null && u.getUserInfo() == null && u.getPort() == -1
        ) for (String domain : domains)
            if (u.getHost().equals(domain) || u.getHost().endsWith("." + domain)) return raw;
        throw new IOException("Unexpected upload URL");
    }

    private String youtubeSession(Publication p, Path file) throws Exception {
        Map<String, Object> status = new HashMap<>();
        status.put("privacyStatus", p.getPrivacy());
        status.put("selfDeclaredMadeForKids", p.getKids());
        var init = send(
            post(
                "https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status",
                "YOUTUBE_TOKEN",
                Map.of("snippet", Map.of("title", p.getTitle(), "description", p.getCaption()), "status", status)
            )
                .header("X-Upload-Content-Type", "video/mp4")
                .header("X-Upload-Content-Length", "" + Files.size(file))
        );
        return checkedUrl(init.headers().firstValue("Location").orElseThrow(), "googleapis.com");
    }

    private String youtube(Publication p, Path file) throws Exception {
        String location;
        try {
            location = youtubeSession(p, file);
        } catch (TokenSource.RefreshUnavailable unavailable) {
            throw new ProviderFailure("YouTube authorization service unavailable", true,
                retryAfter(unavailable.retryAfter()), 0);
        }
        try {
            return required(
                result(request(location, "YOUTUBE_TOKEN").header("Content-Type", "video/mp4").PUT(ofFile(file))),
                "id"
            );
        } catch (IOException failure) {
            if (failure instanceof ProviderFailure f && !f.retryable() && f.http != 308) throw f;
            // A lost final PUT response can mean the video is already on the channel.
            // Query the same session without sending media before authorizing a fresh attempt.
            long size = Files.size(file);
            long wait = failure instanceof ProviderFailure f ? f.retryAfter : 0;
            try {
                return required(result(request(location, "YOUTUBE_TOKEN")
                    .header("Content-Range", "bytes */" + size).PUT(noBody())), "id");
            } catch (ProviderFailure probe) {
                if (probe.http == 308) {
                    throw new ProviderFailure("YouTube confirmed an incomplete upload", true,
                        Math.max(wait, probe.retryAfter), 308);
                }
                throw new ProviderFailure("YouTube upload could not be verified");
            }
        }
    }

    private String instagramBase() {
        String login = value("INSTAGRAM_LOGIN");
        return (login.isBlank() ? InstagramGraph.INSTAGRAM : InstagramGraph.valueOf(login)).base(env);
    }

    public record Receipt(String state, String link) {}

    public Receipt inspect(Publication p) throws Exception {
        String id = p.getRemoteId();
        if (!"SUBMITTED".equals(p.getStatus()) || id == null ||
            !connections().getOrDefault(p.getPlatform(), false)) {
            throw new IllegalArgumentException("This upload is unavailable for verification.");
        }
        if ("YouTube".equals(p.getPlatform()) && id.matches("[a-zA-Z0-9_-]{11}")) {
            JsonNode item = result(request(
                "https://www.googleapis.com/youtube/v3/videos?part=status&id=" + id, "YOUTUBE_TOKEN"
            )).path("items").path(0);
            if (!id.equals(item.path("id").asText())) return new Receipt("Video unavailable", null);
            JsonNode status = item.path("status");
            String state = switch (required(status, "uploadStatus")) {
                case "processed" -> switch (required(status, "privacyStatus")) {
                    case "public" -> "Public";
                    case "unlisted" -> "Unlisted";
                    case "private" -> "Private";
                    default -> "Visibility unknown";
                };
                case "uploaded" -> "Processing";
                case "failed" -> "Processing failed";
                case "rejected" -> "Rejected";
                case "deleted" -> "Deleted";
                default -> "Status unknown";
            };
            return new Receipt(state, "https://www.youtube.com/watch?v=" + id);
        }
        if ("Instagram".equals(p.getPlatform()) && id.matches("[0-9]+")) {
            JsonNode item = result(request(instagramBase() + id + "?fields=id,permalink", "INSTAGRAM_TOKEN"));
            if (!id.equals(required(item, "id"))) throw new IOException("Unexpected media ID");
            return new Receipt("Published", checkedUrl(required(item, "permalink"), "instagram.com"));
        }
        throw new IllegalArgumentException("This destination does not support verification.");
    }

    // Older Studio exports can contain MP4 edit lists and high-bitrate AAC.
    // Prepare a temporary Reel, leaving the reviewed video and YouTube upload untouched.
    void prepareReel(Path file, Path dest) throws Exception {
        String encoder = env.getProperty("autoshorts.ffmpeg.path", "ffmpeg");
        double seconds = MediaProbe.seconds(encoder, file);
        if (seconds < 3 || seconds > 900) {
            throw new ProviderFailure("Instagram requires a full video between 3 seconds and 15 minutes");
        }
        // Re-encoding also corrects anamorphic gameplay, long/open GOPs and unbounded bitrate spikes.
        // Keep long transfers small, with headroom for AAC, muxing and the encoder's VBV buffer.
        int width = seconds > 180 ? 720 : 1080;
        int height = width * 16 / 9;
        int kbps = Math.min(seconds > 180 ? 2700 : 5500, (int) (280_000 * 8 / seconds) - 160);
        String filter = "fps=30,scale=" + width + ":" + height +
            ":force_original_aspect_ratio=decrease:force_divisible_by=2,pad=" + width + ":" + height +
            ":(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p";
        ProcessRunner.run(List.of(
            encoder, "-nostdin", "-v", "error", "-y", "-i", file.toString(),
            "-map", "0:v:0", "-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1",
            "-vf", filter, "-c:v", "libx264", "-preset", "veryfast", "-profile:v", "high", "-level:v", "4.1",
            "-crf", "21", "-maxrate", kbps + "k", "-bufsize", (2 * kbps) + "k",
            "-g", "60", "-keyint_min", "60", "-sc_threshold", "0", "-bf", "0", "-flags", "+cgop",
            "-c:a", "aac", "-profile:a", "aac_low", "-b:a", "128k", "-ar", "48000", "-ac", "2",
            "-use_editlist", "0", "-movflags", "+faststart", dest.toString()
        ), 30);
        if (Files.size(dest) > 300_000_000) throw new ProviderFailure("Reel exceeds 300 MB after conversion");
        if (Math.abs(MediaProbe.seconds(encoder, dest) - seconds) > 0.2) {
            throw new ProviderFailure("Instagram copy differs in length from the reviewed video");
        }
    }

    public boolean temporaryReelLinkEnabled() {
        return env.getProperty("INSTAGRAM_TEMPORARY_LINK", Boolean.class, false);
    }

    private String uploadReel(Publication p, Path file) throws Exception {
        String draft;
        try {
            draft = stageReel(p, file, temporaryReelLinkEnabled());
        } catch (ProviderFailure failure) {
            throw new ProviderFailure(failure.getMessage(), failure.retryable(), failure.retryAfter, failure.http, true);
        }
        return publishReel(draft);
    }

    // A test requires a separate opt-in to hosting and never calls media_publish.
    public String testReel(Publication p, Path file, boolean hosted) throws Exception {
        if (!connections().get("Instagram")) throw new ProviderFailure("Connect Instagram first");
        if (hosted && !temporaryReelLinkEnabled()) throw new ProviderFailure("Temporary links are disabled");
        return stageReel(p, file, hosted);
    }

    private String stageReel(Publication p, Path file, boolean hosted) throws Exception {
        Path temp = Files.createTempFile("autoshorts-reel-", ".mp4");
        try {
            try {
                prepareReel(file, temp);
            } catch (ProviderFailure failure) {
                throw failure;
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new ProviderFailure("Could not prepare the Reel locally. Check FFmpeg and the video file");
            }
            return instagram(p, temp, hosted);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // Cleanup must never turn a confirmed post into an ambiguous failure.
                temp.toFile().deleteOnExit();
            }
        }
    }

    private static final Pattern META_SUBCODE = Pattern.compile("(?<![0-9])2207[0-9]{3}(?![0-9])");

    private ProviderFailure processingFailure(JsonNode response) {
        String state = response.path("status_code").asText();
        if ("EXPIRED".equals(state)) return temporary("Reel draft expired");
        if (!"ERROR".equals(state)) return new ProviderFailure("Unexpected Reel status");
        var match = META_SUBCODE.matcher(response.path("status").asText());
        if (!match.find()) return temporary("Reel processing failed before publication");
        String code = match.group();
        String reason = switch (code) {
            case "2207077" -> "Meta could not process the uploaded file";
            case "2207003" -> "Instagram timed out downloading the Reel";
            case "2207052" -> "Instagram could not fetch the video";
            case "2207026" -> "Instagram rejected the video format";
            case "2207042" -> "Instagram publishing limit reached";
            default -> "Instagram stopped processing the Reel";
        };
        boolean retry = Set.of("2207001", "2207003", "2207020", "2207032", "2207052", "2207053", "2207077").contains(code);
        return new ProviderFailure(reason + " · subcode " + code, retry, 0, 0);
    }

    private String instagram(Publication p, Path file, boolean hosted) throws Exception {
        String stage = hosted ? "opening the temporary video link" : "creating the Reel";
        try (ReelLink link = hosted ? new ReelLink(file) : null) {
            String source = link == null ? "upload_type=resumable" : "video_url=" +
                URLEncoder.encode(link.open(env.getProperty("CLOUDFLARED_PATH", "cloudflared")), StandardCharsets.UTF_8);
            stage = "creating the Reel";
            String graph = instagramBase();
            String user = graph + value("INSTAGRAM_USER_ID");
            var container = result(
                request(user + "/media", "INSTAGRAM_TOKEN")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(
                        ofString(
                            "media_type=REELS&" + source + "&share_to_feed=true&caption=" +
                                URLEncoder.encode(p.getCaption(), StandardCharsets.UTF_8)
                        )
                    )
            );
            String id = required(container, "id");
            if (!hosted) {
                String uri = checkedUrl(required(container, "uri"), "rupload.facebook.com");
                stage = "uploading the video";
                var uploaded = result(
                    request(uri, null)
                        .version(HttpClient.Version.HTTP_1_1)
                        .header("Authorization", "OAuth " + value("INSTAGRAM_TOKEN"))
                        .header("offset", "0")
                        .header("file_size", "" + Files.size(file))
                        .header("Content-Type", "application/octet-stream")
                        .POST(ofFile(file))
                );
                if (!uploaded.path("success").asBoolean()) {
                    throw rejected("Upload rejected", uploaded, 0, 0);
                }
            }
            stage = "processing the video";
            for (int i = 0; i <= 5; i++) {
                if (i > 0) Thread.sleep(60_000);
                var progress = result(request(graph + id + "?fields=status_code,status", "INSTAGRAM_TOKEN"));
                String status = required(progress, "status_code");
                if (status.equals("FINISHED")) return id;
                if (!status.equals("IN_PROGRESS")) throw processingFailure(progress);
            }
            throw temporary("Reel processing timed out before publication");
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            ProviderFailure failure = ex instanceof ProviderFailure f ? f : null;
            boolean retry = failure != null ? failure.retryable() :
                ex instanceof IOException || ex instanceof TimeoutException || ex instanceof ExecutionException;
            String detail = failure == null ? "" : " (" + failure.getMessage() + ")";
            String route = hosted ? "temporary link" : "direct";
            throw new ProviderFailure("Instagram " + route + " upload failed while " + stage + detail, retry,
                failure == null ? 0 : failure.retryAfter, 0);
        }
    }

    public String publishReel(String id) throws ProviderFailure {
        try {
            return required(result(request(instagramBase() + value("INSTAGRAM_USER_ID") + "/media_publish", "INSTAGRAM_TOKEN")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(ofString("creation_id=" + URLEncoder.encode(id, StandardCharsets.UTF_8)))), "id");
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            ProviderFailure failure = ex instanceof ProviderFailure f ? f : null;
            // Never repeat an ambiguous final publish. Only a definite rate rejection is retryable.
            boolean retry = failure != null && failure.http == 429 && failure.retryable();
            String detail = failure == null ? "" : " (" + failure.getMessage() + ")";
            throw new ProviderFailure("Instagram failed while publishing the Reel" + detail, retry,
                failure == null ? 0 : failure.retryAfter, 0);
        }
    }

    public JsonNode creator() throws Exception {
        if (!connections().get("TikTok")) throw new IllegalArgumentException("Connect TikTok first.");
        return result(post(TIKTOK + "creator_info/query/", "TIKTOK_TOKEN", Map.of())).path("data");
    }

    private String tiktok(Publication p, Path file) throws Exception {
        JsonNode creator = creator();
        if (
            !required(creator, "creator_username").equals(p.getCreator()) ||
            !json.convertValue(creator.path("privacy_level_options"), List.class).contains(p.getPrivacy()) ||
            (p.isComments() && creator.path("comment_disabled").asBoolean()) ||
            (p.isDuet() && creator.path("duet_disabled").asBoolean()) ||
            (p.isStitch() && creator.path("stitch_disabled").asBoolean())
        ) throw new IOException("Creator settings changed.");
        long size = Files.size(file);
        int chunk = (int) Math.min(10000000, size);
        int total = (int) (size / chunk);
        var info = Map.of(
            "title",
            p.getCaption(),
            "privacy_level",
            p.getPrivacy(),
            "disable_comment",
            !p.isComments(),
            "disable_duet",
            !p.isDuet(),
            "disable_stitch",
            !p.isStitch(),
            "is_aigc",
            true
        );
        var source = Map.of(
            "source",
            "FILE_UPLOAD",
            "video_size",
            size,
            "chunk_size",
            chunk,
            "total_chunk_count",
            total
        );
        var data = result(
            post(TIKTOK + "video/init/", "TIKTOK_TOKEN", Map.of("post_info", info, "source_info", source))
        ).path("data");
        String url = checkedUrl(
            required(data, "upload_url"),
            "tiktokapis.com",
            "tiktok.com",
            "tiktokv.com",
            "tiktokcdn.com"
        );
        String publishId = required(data, "publish_id");
        try (var input = Files.newInputStream(file)) {
            for (int i = 0; i < total; i++) {
                long start = (long) i * chunk;
                int len = i == total - 1 ? (int) (size - start) : chunk;
                byte[] bytes = input.readNBytes(len);
                if (bytes.length != len) throw new EOFException();
                var transfer = request(url, null)
                    .header("Content-Type", "video/mp4")
                    .header("Content-Range", "bytes " + start + "-" + (start + len - 1) + "/" + size)
                    .PUT(ofByteArray(bytes));
                if (i < total - 1) {
                    send(transfer);
                } else {
                    try {
                        send(transfer);
                    } catch (IOException failure) {
                        return verifyTikTok(publishId, failure);
                    }
                }
            }
        }
        return publishId;
    }

    private String verifyTikTok(String publishId, IOException failure) throws Exception {
        JsonNode status;
        try {
            status = result(post(TIKTOK + "status/fetch/", "TIKTOK_TOKEN", Map.of("publish_id", publishId))).path("data");
        } catch (IOException probe) {
            throw new ProviderFailure("TikTok upload status unavailable");
        }
        if ("PUBLISH_COMPLETE".equals(status.path("status").asText())) return publishId;
        if ("FAILED".equals(status.path("status").asText()) && "internal".equals(status.path("fail_reason").asText())) {
            long delay = failure instanceof ProviderFailure f ? f.retryAfter : 0;
            throw new ProviderFailure("TikTok reported a temporary upload failure", true, delay, 0);
        }
        throw new ProviderFailure("TikTok post could not be confirmed");
    }
}
