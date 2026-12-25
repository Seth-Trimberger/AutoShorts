package com.autoshorts.scraper.service.video;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.autoshorts.scraper.config.AutoShortsProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.*;
import java.nio.file.*;
import com.autoshorts.scraper.service.TokenSource;
import com.autoshorts.scraper.service.MediaFiles;
import com.autoshorts.scraper.Model.Story;
import org.springframework.mock.env.MockEnvironment;
import org.junit.jupiter.api.io.TempDir;
import java.util.*;
import java.util.concurrent.Flow;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NarrationTest {
    private final AutoShortsProperties properties = new AutoShortsProperties();
    private final TokenSource tokens = new TokenSource(new MockEnvironment()
        .withProperty("autoshorts.tts.elevenlabs-key", "test-key"), new ObjectMapper());
    private final VoiceResolver voices = new VoiceResolver(properties, tokens, "eGSd0uV8dNQnZuEEX9lu");

    @Test
    void defaultAndRotationNeverSelectPaidVoices() {
        assertEquals("en-US-AndrewMultilingualNeural", voices.resolveVoice(""));
        assertEquals("en-US-AvaMultilingualNeural", voices.resolveVoice("Ava"));
        assertEquals("en-GB-SoniaNeural", voices.resolveVoice("SoniaNeural"));
        assertEquals("en-IE-EmilyNeural", voices.require("en-IE-EmilyNeural").id());
        assertEquals("eleven:adam", voices.resolveVoice("Adam"));
        properties.getTts().setVoices(List.of("eleven:adam", "en-US-AvaMultilingualNeural"));
        assertEquals("en-US-AvaMultilingualNeural", voices.resolveVoice("random"));
        properties.getTts().setVoiceMode("random");
        assertEquals("en-US-AvaMultilingualNeural", voices.resolveVoice(null));
        assertThrows(IllegalArgumentException.class, () -> voices.resolveVoice("eleven:unknown"));
    }

    @Test
    void questionFlowsIntoBodyWithoutDoublePunctuation() {
        assertEquals("Am I in the wrong for leaving? I left.", NarrationScript.build("AITAH for leaving?", "I left."));
        assertEquals("Would I be in the wrong for leaving? Tomorrow.", NarrationScript.build("WIBTA for leaving", "Tomorrow."));
        assertEquals("Am I overreacting? Maybe.", NarrationScript.build("AIO?", "Maybe."));
        assertEquals("She said “Why?” I froze.", NarrationScript.build("She said “Why?”", "I froze."));
        assertEquals("Last ferry. AITA is quoted.", NarrationScript.build("Last ferry", "AITA is quoted."));
    }

    @Test
    void chunksKeepEveryCharacterAndPreferSentenceBoundaries() {
        String text = "Next. ".repeat(1500) + "x".repeat(40500);
        var parts = ElevenLabsSpeech.split(text);
        assertEquals(text, String.join("", parts));
        assertTrue(parts.stream().allMatch(s -> !s.isEmpty() && s.length() <= 9500));
        assertTrue(parts.get(0).endsWith(". "));
    }

    @Test
    @SuppressWarnings("unchecked")
    void elevenLabsUsesSelectedVoiceAndNeverForwardsProviderErrors() throws Exception {
        var client = mock(HttpClient.class);
        var mapper = new ObjectMapper();
        var eleven = new ElevenLabsSpeech(tokens, mapper, client);
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(client.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("audio/mpeg")), (k,v) -> true));
        when(response.body()).thenReturn(new byte[] {1, 2, 3});
        var voice = voices.require("eleven:jade");
        assertArrayEquals(new byte[] {1, 2, 3}, eleven.generate(voice, List.of("First.", "Then.", "Last."), 1));
        var capture = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(capture.capture(), any());
        HttpRequest req = capture.getValue();
        assertEquals("/v1/text-to-speech/g7LVvkPWALzPxOQbF6OE", req.uri().getPath());
        assertEquals("test-key", req.headers().firstValue("xi-api-key").orElseThrow());
        var receiver = HttpResponse.BodySubscribers.ofByteArray();
        req.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription s) { receiver.onSubscribe(s); }
            public void onNext(ByteBuffer b) { receiver.onNext(List.of(b)); }
            public void onError(Throwable t) { receiver.onError(t); }
            public void onComplete() { receiver.onComplete(); }
        });
        var body = mapper.readTree(receiver.getBody().toCompletableFuture().join());
        assertEquals("eleven_multilingual_v2", body.path("model_id").asText());
        assertEquals("Then.", body.path("text").asText());
        assertEquals("First.", body.path("previous_text").asText());
        assertEquals("Last.", body.path("next_text").asText());
        assertEquals(1.03, body.at("/voice_settings/speed").asDouble(), 0.001);
        when(response.statusCode()).thenReturn(401);
        when(response.body()).thenReturn("private story".getBytes());
        var error = assertThrows(ElevenLabsSpeech.SpeechException.class,
            () -> eleven.generate(voice, List.of("secret"), 0));
        assertFalse(error.getMessage().contains("private"));
        assertFalse(error.getMessage().contains("test-key"));
    }

    @Test
    void paidCacheSurvivesRestartAndRejectsStaleAudio(@TempDir Path dir) throws Exception {
        properties.getAssets().setAudioDir(dir.toString());
        var eleven = mock(ElevenLabsSpeech.class);
        var edge = mock(EdgeTtsService.class);
        var service = new NarrationService(properties, voices, edge, eleven);
        var voice = voices.require("eleven:jade");
        String text = "Private story";
        String fingerprint = NarrationCache.fingerprint(voice, text);
        Path audio = properties.getAssets().audioPath("abc");
        NarrationCache.store(Files.writeString(dir.resolve("mix"), "sample"), audio, fingerprint);
        assertFalse(Files.readString(NarrationCache.receipt(audio)).contains(text));
        assertEquals(audio, service.synthesize("abc", text, voice.id()));
        verifyNoInteractions(eleven, edge);
        assertFalse(NarrationCache.matches(audio, NarrationCache.fingerprint(voice, "Edited")));
        assertFalse(NarrationCache.matches(audio, NarrationCache.fingerprint(voices.require("eleven:adam"), text)));
        Files.writeString(audio, "broken");
        assertFalse(NarrationCache.matches(audio, fingerprint));
        var andrew = voices.require(voices.resolveVoice("Andrew"));
        NarrationCache.store(Files.writeString(dir.resolve("mix"), "edge"), audio,
            NarrationCache.fingerprint(andrew, text));
        assertFalse(NarrationCache.matches(audio, fingerprint));
        assertEquals(audio, service.synthesize("abc", text, andrew.id()));
        verifyNoInteractions(eleven, edge);
        NarrationCache.store(Files.writeString(dir.resolve("mix"), "new"), audio, fingerprint);
        Story story = new Story();
        story.setRedditId("abc");
        new MediaFiles(properties).remove(story);
        assertFalse(Files.exists(audio));
        assertFalse(Files.exists(NarrationCache.receipt(audio)));
    }
}
