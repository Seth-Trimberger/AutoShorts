package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import static java.nio.charset.StandardCharsets.UTF_8;

// Validate the inputs and the finished MP3 or SRT independently, without storing the script or key.
public final class NarrationCache {
    private NarrationCache() {}

    public static Path receipt(Path audio) {
        return audio.resolveSibling(audio.getFileName() + ".sha256");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String fingerprint(VoiceResolver.Voice voice, String script) {
        // Bump the revision when the shared synthesis or post-processing settings change.
        String model = voice.paid() ? ElevenLabsSpeech.MODEL : "edge";
        return hash("v1\n" + model + "\n" + voice + "\n" + script);
    }

    static String captionFingerprint(AutoShortsProperties properties, Path audio, String script) throws IOException {
        // Only inputs that affect the subtitle text or timeline belong here. Styling is applied by FFmpeg.
        var captions = properties.getCaptions();
        return hash(String.join("\n", "captions-v1", checksum(audio), properties.getWhisper().getModel(),
            captions.getMode().name(), Integer.toString(captions.getMaxWordsPerChunk()),
            Integer.toString(captions.getMaxWordsPerLine()), Integer.toString(captions.getMaxCharsPerLine()),
            captions.getPolish(), script));
    }

    private static String hash(String input) {
        return HexFormat.of().formatHex(sha256().digest(input.getBytes(UTF_8)));
    }

    static String checksum(Path audio) throws IOException {
        var digest = sha256();
        try (var stream = new DigestInputStream(Files.newInputStream(audio), digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public record Status(boolean audio, boolean captions) {}

    public static Status status(AutoShortsProperties properties, String id, VoiceResolver.Voice voice,
                                String script) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid story ID");
        Path audio = properties.getAssets().audioPath(id);
        if (!matches(audio, fingerprint(voice, script))) return new Status(false, false);
        Path captions = properties.getAssets().captionPath(id);
        return new Status(true, matches(captions, captionFingerprint(properties, audio, script)));
    }

    static boolean matches(Path audio, String fingerprint) throws IOException {
        Path meta = receipt(audio);
        if (!Files.isRegularFile(audio) || !Files.isRegularFile(meta) || Files.size(audio) == 0
                || Files.size(meta) != 129) return false;
        String saved = new String(Files.readAllBytes(meta), UTF_8);
        return saved.startsWith(fingerprint + " ") && saved.endsWith(checksum(audio));
    }

    static Path store(Path processed, Path output, String fingerprint) throws IOException {
        Path meta = receipt(output);
        if (Files.size(processed) == 0) throw new IOException("Cannot cache an empty media file.");
        Path temp = Files.createTempFile(output.getParent(), "receipt-", ".tmp");
        try {
            Files.writeString(temp, fingerprint + " " + checksum(processed));
            Files.move(processed, output, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp, meta, StandardCopyOption.REPLACE_EXISTING);
            return output;
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
