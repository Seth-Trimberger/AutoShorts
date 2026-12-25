package com.autoshorts.scraper.publishing;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.autoshorts.scraper.service.TokenSource;
import com.autoshorts.scraper.util.ProcessRunner;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class ReelEncodingTest {
    @Test
    void normalizesNonSquareVideoWithoutChangingTheOriginal(@TempDir Path dir) throws Exception {
        for (String tool : List.of("ffmpeg", "ffprobe")) {
            assumeTrue(java.util.Arrays.stream(System.getenv("PATH").split(java.io.File.pathSeparator))
                .anyMatch(folder -> Files.isExecutable(Path.of(folder, tool))), tool + " missing");
        }
        var env = new MockEnvironment();
        var json = new ObjectMapper();
        Path input = dir.resolve("original.mp4"), reel = dir.resolve("reel.mp4"), info = dir.resolve("probe.json");
        ProcessRunner.run(List.of("ffmpeg", "-nostdin", "-f", "lavfi", "-i",
            "color=size=180x320:rate=25,setsar=99/100", "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono",
            "-t", "4", "-c:v", "libx264", "-c:a", "aac", input.toString()), 1);
        var original = Files.readAllBytes(input);
        new Platforms(env, json, new TokenSource(env, json)).prepareReel(input, reel);
        assertArrayEquals(original, Files.readAllBytes(input));
        ProcessRunner.run(List.of("ffprobe", "-v", "error", "-show_streams", "-of", "json", reel.toString()), 1, info);
        var streams = json.readTree(info.toFile()).get("streams");
        var video = streams.get(0);
        assertEquals("h264", video.get("codec_name").asText());
        assertEquals("1:1", video.get("sample_aspect_ratio").asText());
        assertEquals("30/1", video.get("r_frame_rate").asText());
        assertEquals("yuv420p", video.get("pix_fmt").asText());
        assertEquals(0, video.get("has_b_frames").asInt());
        var audio = streams.get(1);
        assertEquals("aac", audio.get("codec_name").asText());
        assertEquals(48000, audio.get("sample_rate").asInt());
        assertEquals(2, audio.get("channels").asInt());
        var mp4 = Files.readString(reel, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(mp4.indexOf("moov") > 0 && mp4.indexOf("moov") < mp4.indexOf("mdat"));
        assertFalse(mp4.substring(0, mp4.indexOf("mdat")).contains("elst"));
    }
}
