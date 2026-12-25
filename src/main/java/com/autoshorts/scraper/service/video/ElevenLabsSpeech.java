package com.autoshorts.scraper.service.video;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import com.autoshorts.scraper.service.TokenSource;
import org.springframework.stereotype.Service;

@Service
public class ElevenLabsSpeech {
    public static class SpeechException extends IOException {
        SpeechException(String message) { super(message); }
    }

    static final String MODEL = "eleven_multilingual_v2";
    private final TokenSource tokens;
    private final ObjectMapper json;
    private final HttpClient client;

    @Autowired
    public ElevenLabsSpeech(TokenSource tokens, ObjectMapper json) {
        this(tokens, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12)).build());
    }

    ElevenLabsSpeech(TokenSource tokens, ObjectMapper json, HttpClient client) {
        this.tokens = tokens;
        this.json = json;
        this.client = client;
    }

    byte[] generate(VoiceResolver.Voice voice, List<String> chunks, int index)
        throws IOException, InterruptedException {
        String key = tokens.elevenLabsKey();
        if (key.isEmpty()) throw new IllegalArgumentException("Add your ElevenLabs API key in Settings.");
        if (!voice.elevenId().matches("[A-Za-z0-9]{20}")) throw new IllegalArgumentException(
            "Check the configured ElevenLabs voice ID.");
        var body = json.createObjectNode();
        body.put("model_id", MODEL);
        body.put("text", chunks.get(index));
        body.putObject("voice_settings").put("speed", 1 + voice.rate() / 100.0)
            .put("stability", voice.stability()).put("similarity_boost", 0.75).put("style", 0);
        if (index > 0) {
            String prev = chunks.get(index - 1);
            body.put("previous_text", prev.substring(Math.max(0, prev.length() - 300)));
        }
        if (index + 1 < chunks.size()) {
            String next = chunks.get(index + 1);
            body.put("next_text", next.substring(0, Math.min(300, next.length())));
        }
        URI url = URI.create("https://api.elevenlabs.io/v1/text-to-speech/" + voice.elevenId()
            + "?output_format=mp3_44100_128");
        HttpResponse<byte[]> result;
        try {
            var request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(5))
                .header("xi-api-key", key).header("Content-Type", "application/json")
                .header("Accept", "audio/mpeg")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            result = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException | IllegalArgumentException e) {
            // Never surface headers, text or an upstream error body in the queue.
            throw new SpeechException("ElevenLabs request failed. Check the API key and connection.");
        }
        if (result.statusCode() != 200) throw new SpeechException(switch (result.statusCode()) {
            case 401, 403 -> "Check your ElevenLabs API key, voice access and credit balance.";
            case 404 -> "Add " + voice.name() + " to My Voices in ElevenLabs or choose another narrator.";
            case 429 -> "ElevenLabs is busy or rate limited. Check your usage before trying again.";
            default -> "ElevenLabs could not narrate this story (HTTP " + result.statusCode() + ").";
        });
        if (!result.headers().firstValue("Content-Type").orElse("").startsWith("audio/") ||
            result.body().length == 0) throw new SpeechException("ElevenLabs returned no audio.");
        return result.body();
    }

    // Stay below the model's 10,000 character limit and prefer complete sentences.
    static List<String> split(String text) {
        var chunks = new ArrayList<String>();
        int start = 0;
        while (text.length() - start > 9500) {
            int end = start + 9500;
            int space = -1;
            for (int i = end - 1; i >= start + 4750; i--) {
                if (!Character.isWhitespace(text.charAt(i))) continue;
                if (space < 0) space = i + 1;
                if (text.charAt(i) == '\n' || ".!?".indexOf(text.charAt(i - 1)) >= 0) {
                    space = i + 1;
                    break;
                }
            }
            if (space > 0) end = space;
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            chunks.add(text.substring(start, end));
            start = end;
        }
        chunks.add(text.substring(start));
        return chunks;
    }
}
