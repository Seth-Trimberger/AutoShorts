package com.autoshorts.scraper.service.video;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.autoshorts.scraper.service.TokenSource;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class VoiceResolver {
    public record Voice(String id, String name, String style, String elevenId, int rate, double stability) {
        public boolean paid() {
            return elevenId != null;
        }
    }

    private final AutoShortsProperties.Tts tts;
    private final Map<String, Voice> voices = new LinkedHashMap<>();
    private final TokenSource tokens;

    public VoiceResolver(AutoShortsProperties properties,
                         TokenSource tokens,
                         @Value("${autoshorts.tts.adam-id}") String adamId) {
        tts = properties.getTts();
        this.tokens = tokens;
        // Keep saved selections available without returning them to the random pool.
        addEdge("en-US-AndrewMultilingualNeural");
        addEdge("en-US-AvaMultilingualNeural");
        for (String id : List.of("en-GB-RyanNeural", "en-GB-SoniaNeural", "en-IE-EmilyNeural", "en-AU-NatashaNeural"))
            addEdge(id);
        for (String id : tts.getVoices()) addEdge(id);
        addEdge(tts.getVoice());
        add("Adam", "Firm, dramatic", adamId, 7, 0.45);
        add("Sawyer", "Low, suspenseful", "8dEUmyPMdDdK91vboYih", 6, 0.48);
        add("Jade", "Upbeat, expressive", "g7LVvkPWALzPxOQbF6OE", 3, 0.42);
        add("Maisie", "Casual, friendly", "QtY3JBOUKEB5xzrRfOKc", 4, 0.45);
    }

    private void addEdge(String id) {
        if (!id.contains(":")) voices.computeIfAbsent(id, VoiceResolver::edge);
    }

    private void add(String name, String style, String providerId, int rate, double stability) {
        String id = "eleven:" + name.toLowerCase(Locale.ROOT);
        voices.put(id, new Voice(id, name, style, providerId, rate, stability));
    }

    private static Voice edge(String id) {
        String name = id.substring(id.lastIndexOf('-') + 1).replaceFirst("(Multilingual)?Neural$", "");
        String style = switch (id) {
            case "en-US-AndrewMultilingualNeural" -> "Warm, conversational";
            case "en-US-AvaMultilingualNeural" -> "Bright, personal";
            default -> id.substring(0, Math.max(0, id.lastIndexOf('-')));
        };
        return new Voice(id, name, style, null, 0, 0);
    }

    public List<Voice> catalog() {
        return List.copyOf(voices.values());
    }

    public boolean available(Voice voice) {
        return !voice.paid() || !tokens.elevenLabsKey().isEmpty();
    }

    public Voice require(String id) {
        Voice voice = voices.get(id);
        if (voice == null) throw new IllegalArgumentException("Choose a listed narrator.");
        if (!available(voice)) throw new IllegalArgumentException(
            "Add your ElevenLabs API key in Settings or choose an Edge narrator.");
        return voice;
    }

    public boolean randomDefault() {
        return "random".equalsIgnoreCase(tts.getVoiceMode());
    }

    public String resolveVoice(String override) {
        String id = override == null ? "" : override.strip();
        if ((id.isEmpty() && randomDefault()) || id.equals("random")) {
            var pool = tts.getVoices().stream().filter(v -> !v.contains(":") && v.contains("-")).toList();
            if (pool.isEmpty()) return "en-US-AndrewMultilingualNeural";
            return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
        }
        if (id.isEmpty()) id = tts.getVoice();
        for (Voice v : voices.values()) {
            if (v.id().equalsIgnoreCase(id) || v.name().equalsIgnoreCase(id) ||
                v.id().endsWith("-" + id)) return v.id();
        }
        // The CLI also accepts Edge voices outside the Studio menu.
        if (id.contains(":")) throw new IllegalArgumentException("Unknown narrator.");
        return id.contains("-") ? id : "en-US-" + id;
    }

    public Voice profile(String id) {
        return voices.containsKey(id) || id.startsWith("eleven:") ? require(id) : edge(id);
    }
}
