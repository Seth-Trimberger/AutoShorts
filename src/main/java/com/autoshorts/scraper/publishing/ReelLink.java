package com.autoshorts.scraper.publishing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** A separate, short-lived origin for exactly one approved Reel. Never proxy Studio. */
final class ReelLink implements AutoCloseable {
    private static final Pattern HOST = Pattern.compile("https://[a-z0-9-]+[.]trycloudflare[.]com(?=\\s|$)");
    private static final Pattern RANGE = Pattern.compile("bytes=([0-9]{0,15})-([0-9]{0,15})");
    private final String path = "/" + UUID.randomUUID() + ".mp4";
    private final HttpServer origin;
    private final ExecutorService streams = Executors.newFixedThreadPool(4);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Thread shutdown = new Thread(this::close, "reel-cleanup");
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private Process tunnel;

    ReelLink(Path video) throws IOException {
        long size = Files.size(video);
        if (size == 0) throw new IOException("Empty Reel");
        origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        origin.createContext("/", exchange -> serve(exchange, video, size));
        origin.setExecutor(streams);
        origin.start();
        Runtime.getRuntime().addShutdownHook(shutdown);
        timer.schedule(this::close, 8, TimeUnit.MINUTES);
    }

    URI local() {
        return URI.create("http://127.0.0.1:" + origin.getAddress().getPort() + path);
    }

    String open(String executable) throws Exception {
        var builder = new ProcessBuilder(executable, "tunnel", "--no-autoupdate", "--grace-period", "1s",
            "--url", local().resolve("/").toString()).redirectErrorStream(true);
        builder.environment().keySet().retainAll(java.util.Set.of("PATH", "TMPDIR", "LANG", "SYSTEMROOT"));
        tunnel = builder.start();
        var host = new CompletableFuture<String>();
        var connected = new CompletableFuture<Void>();
        Process process = tunnel;
        Thread reader = new Thread(() -> {
            try (var lines = process.inputReader()) {
                String line;
                while ((line = lines.readLine()) != null) {
                    if (line.contains("Registered tunnel connection")) connected.complete(null);
                    var match = HOST.matcher(line);
                    if (match.find()) host.complete(match.group());
                }
            } catch (IOException ignored) {
                // Never copy the temporary URL or tunnel output into Studio logs.
            } finally {
                connected.completeExceptionally(new IOException("Tunnel disconnected"));
                host.completeExceptionally(new IOException("Temporary link unavailable"));
            }
        }, "reel-tunnel");
        reader.setDaemon(true);
        reader.start();
        URI uri = URI.create(host.get(35, TimeUnit.SECONDS) + path);
        connected.get(35, TimeUnit.SECONDS);
        // A fresh hostname can be negatively cached by this Mac. Confirm the local
        // origin here and let Meta verify the external fetch during processing.
        var head = HttpRequest.newBuilder(local()).method("HEAD", HttpRequest.BodyPublishers.noBody())
            .timeout(Duration.ofSeconds(5)).build();
        var response = HttpClient.newHttpClient().send(head, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() != 200 || !process.isAlive() || closed.get()) {
            throw new IOException("Temporary link unavailable");
        }
        return uri.toString();
    }

    private void serve(HttpExchange request, Path file, long size) throws IOException {
        try (request) {
            String method = request.getRequestMethod();
            if (!path.equals(request.getRequestURI().getRawPath()) ||
                !(method.equals("GET") || method.equals("HEAD"))) {
                request.sendResponseHeaders(404, -1);
                return;
            }
            var headers = request.getResponseHeaders();
            headers.set("Content-Type", "video/mp4");
            headers.set("Cache-Control", "private, no-store");
            headers.set("Accept-Ranges", "bytes");
            String range = request.getRequestHeaders().getFirst("Range");
            long first = 0, last = size - 1;
            if (range != null) {
                var match = RANGE.matcher(range);
                if (!match.matches() || range.equals("bytes=-")) first = size;
                else if (match.group(1).isEmpty()) first = Math.max(0, size - Long.parseLong(match.group(2)));
                else {
                    first = Long.parseLong(match.group(1));
                    if (!match.group(2).isEmpty()) last = Math.min(last, Long.parseLong(match.group(2)));
                }
                if (first > last) {
                    headers.set("Content-Range", "bytes */" + size);
                    request.sendResponseHeaders(416, -1);
                    return;
                }
                headers.set("Content-Range", "bytes " + first + "-" + last + "/" + size);
            }
            long count = last - first + 1;
            headers.set("Content-Length", Long.toString(count));
            request.sendResponseHeaders(range == null ? 200 : 206, method.equals("HEAD") ? -1 : count);
            if (method.equals("HEAD")) return;
            try (FileChannel input = FileChannel.open(file);
                 var out = Channels.newChannel(request.getResponseBody())) {
                while (count > 0) {
                    long sent = input.transferTo(first, count, out);
                    if (sent == 0) break;
                    first += sent;
                    count -= sent;
                }
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (tunnel != null) tunnel.destroyForcibly();
        origin.stop(0);
        streams.shutdownNow();
        timer.shutdownNow();
        try {
            Runtime.getRuntime().removeShutdownHook(shutdown);
        } catch (IllegalStateException ignored) {
            // JVM shutdown is already in progress.
        }
    }
}
