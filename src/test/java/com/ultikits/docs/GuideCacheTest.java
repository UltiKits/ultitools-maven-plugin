package com.ultikits.docs;

import com.ultikits.ulticloud.RecordingLog;
import com.ultikits.ulticloud.StubServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import junit.framework.TestCase;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

public class GuideCacheTest extends TestCase {
    private static final String SNAPSHOT = "7.1.0-SNAPSHOT";
    private static final String RELEASE = "7.0.0";
    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");

    private final GuideCache guide = new GuideCache(Clock.fixed(NOW, ZoneOffset.UTC));
    private final RecordingLog log = new RecordingLog();
    private Path root;
    private Path repository;
    private Path output;
    private StubServer server;

    @Override
    protected void setUp() throws IOException {
        root = Files.createTempDirectory("docs-guide-test");
        repository = root.resolve("repository");
        output = root.resolve("target/ultitools-docs");
        server = new StubServer();
    }

    @Override
    protected void tearDown() throws IOException {
        server.close();
        BundleReaderTest.deleteTree(root);
    }

    public void testSnapshotAtOrBelowTtlDoesNotUseNetwork() throws IOException {
        for (long hours : new long[] {23, 24}) {
            seed(SNAPSHOT, NOW.minus(Duration.ofHours(hours)));
            run(SNAPSHOT, false, false);
            assertEquals("old", read(output.resolve("guide/llms-full.txt")));
        }
        assertEquals(0, server.requests().size());
    }

    public void testExpiredSnapshotRefreshesAndResetsTtl() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofHours(24)).minusSeconds(1));
        textReply(SNAPSHOT, "new");
        run(SNAPSHOT, false, false);
        assertFetchedSnapshot();
        run(SNAPSHOT, false, false);
        assertEquals(1, server.requests().size());
    }

    public void testUpdateSnapshotsRefreshesFreshSnapshot() throws IOException {
        seed(SNAPSHOT, NOW);
        textReply(SNAPSHOT, "new");
        run(SNAPSHOT, false, true);
        assertFetchedSnapshot();
    }

    public void testFailedRefreshPreservesCacheAndTimestamp() throws IOException {
        Instant previous = NOW.minus(Duration.ofDays(2));
        seed(SNAPSHOT, previous);
        server.on("GET", route(SNAPSHOT), 404, "not found");
        run(SNAPSHOT, false, false);
        assertEquals(1, server.requests().size());
        assertEquals(previous, Files.getLastModifiedTime(cached(SNAPSHOT)).toInstant());
        assertEquals("old", read(cached(SNAPSHOT)));
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
        Files.delete(output.resolve("guide/llms-full.txt"));

        runAt(NOW.plus(Duration.ofHours(23)), SNAPSHOT, false, false);
        assertEquals("No retry while the refresh failure is fresh", 1, server.requests().size());
        assertEquals(previous, Files.getLastModifiedTime(cached(SNAPSHOT)).toInstant());
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
        assertEquals(1L, logCount("WARN"));
        assertEquals(1L, logCount("DEBUG"));
    }

    public void testUnavailableReleaseRetriesAtFailureTtl() throws IOException {
        Instant expiry = NOW.plus(Duration.ofHours(24));
        server.on("GET", route(RELEASE), 404, "not found");
        server.on("GET", route(RELEASE), 503, "unavailable");

        run(RELEASE, false, false);
        runAt(expiry.minusSeconds(1), RELEASE, false, false);
        assertEquals("No request after the initial 404 until the failure expires", 1, server.requests().size());
        assertEquals(1L, logCount("WARN"));
        assertEquals(1L, logCount("DEBUG"));
        assertTrue(log.all().contains("HTTP 404"));
        assertFalse(Files.exists(output.resolve("guide/llms-full.txt")));
        assertEquals(NOW, Files.getLastModifiedTime(failureMarker(RELEASE)).toInstant());
        assertTrue(read(failureMarker(RELEASE)).contains("HTTP 404"));

        runAt(expiry, RELEASE, false, false);
        assertEquals(2, server.requests().size());
        assertEquals(2L, logCount("WARN"));
        assertEquals(expiry, Files.getLastModifiedTime(failureMarker(RELEASE)).toInstant());
        assertTrue(read(failureMarker(RELEASE)).contains("HTTP 503"));

        runAt(expiry.plusSeconds(1), RELEASE, false, false);
        assertEquals("The new failure starts its own 24-hour window", 2, server.requests().size());
    }

    public void testUpdateSnapshotsRetriesFreshFailureAndSuccessClearsMarkerForBothVersions() throws IOException {
        for (String version : new String[] {RELEASE, SNAPSHOT}) {
            int before = server.requests().size();
            server.on("GET", route(version), 503, "unavailable");
            textReply(version, "guide for " + version);

            run(version, false, false);
            assertTrue("The failed download should leave a marker for " + version,
                    Files.isRegularFile(failureMarker(version)));
            run(version, false, true);
            assertEquals("-U should bypass a recent failure for " + version, before + 2, server.requests().size());
            assertEquals("guide for " + version, read(output.resolve("guide/llms-full.txt")));
            assertEquals("guide for " + version, read(cached(version)));
            assertFalse(Files.exists(failureMarker(version)));
        }
    }

    public void testOfflineIgnoresFailureMarkerAndPreservesOfflineWarnings() throws IOException {
        server.on("GET", route(RELEASE), 404, "not found");
        run(RELEASE, false, false);
        Path marker = failureMarker(RELEASE);
        String failure = read(marker);
        log.lines().clear();

        runAt(NOW.plusSeconds(1), RELEASE, true, true);
        assertEquals(1, server.requests().size());
        assertEquals(1L, logCount("WARN"));
        assertTrue(log.all().contains("Maven is offline"));
        assertEquals(0L, logCount("DEBUG"));
        assertEquals(NOW, Files.getLastModifiedTime(marker).toInstant());
        assertEquals(failure, read(marker));

        run(SNAPSHOT, true, false);
        assertFalse(Files.exists(failureMarker(SNAPSHOT)));
    }

    public void testReleaseCacheIsNeverRefreshedEvenWithUpdateSnapshots() throws IOException {
        seed(RELEASE, NOW.minus(Duration.ofDays(365)));
        run(RELEASE, false, true);
        assertEquals(0, server.requests().size());
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
    }

    public void testOfflineUsesStaleCacheEvenWithUpdateSnapshots() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofDays(2)));
        run(SNAPSHOT, true, true);
        assertEquals(0, server.requests().size());
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
    }

    public void testNonTextResponseIsNotCached() {
        server.on("GET", route(RELEASE), 200, "{\"not\":\"a guide\"}");
        run(RELEASE, false, false);
        assertEquals(1, server.requests().size());
        assertTrue(log.all(), log.all().contains("Content-Type"));
        assertFalse(Files.exists(cached(RELEASE)));
        assertFalse(Files.exists(output.resolve("guide/llms-full.txt")));
    }

    public void testRedirectIsNotFollowed() {
        server.on("GET", route(RELEASE), 302, "redirect", Collections.singletonMap("Location", "/other"));
        run(RELEASE, false, false);
        assertEquals(1, server.requests().size());
        assertTrue(log.all(), log.all().contains("HTTP 302"));
        assertFalse(Files.exists(cached(RELEASE)));
    }

    public void testTruncatedRefreshKeepsCacheWithoutTemporaryFiles() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofDays(2)));
        serveSnapshot(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, 5);
            try {
                exchange.getResponseBody().write('x');
            } finally {
                exchange.close();
            }
        });
        assertEquals("old", read(cached(SNAPSHOT)));
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
        assertEquals(1L, logCount("WARN"));
        try (Stream<Path> files = Files.list(cached(SNAPSHOT).getParent())) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    public void testSlowButSteadyDownloadCanTakeLongerThanTenSeconds() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofDays(2)));
        long started = System.nanoTime();
        LongSupplier acceleratedTime = () -> (System.nanoTime() - started) * 16;
        GuideCache timedGuide = new GuideCache(Clock.fixed(NOW, ZoneOffset.UTC), () -> true,
                acceleratedTime, Duration.ofSeconds(15), Duration.ofMinutes(5));
        serveSnapshot(timedGuide, exchange -> sendChunks(exchange, 13, 13, 60));
        assertTrue(acceleratedTime.getAsLong() > Duration.ofSeconds(10).toNanos());
        assertEquals("xxxxxxxxxxxxx", read(cached(SNAPSHOT)));
        assertEquals("xxxxxxxxxxxxx", read(output.resolve("guide/llms-full.txt")));
        assertFalse(Files.exists(failureMarker(SNAPSHOT)));
    }

    public void testStalledResponseExceedsNoProgressDeadline() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofDays(2)));
        GuideCache timedGuide = new GuideCache(Clock.fixed(NOW, ZoneOffset.UTC), () -> true,
                System::nanoTime, Duration.ofMillis(400), Duration.ofSeconds(4));
        serveSnapshot(timedGuide, exchange -> sendChunks(exchange, 2, 2, 1200));
        assertFailedTransferKeepsSnapshot("Guide download made no progress");
    }

    public void testTricklingResponseExceedsTotalDeadlineDespiteProgress() throws IOException {
        seed(SNAPSHOT, NOW.minus(Duration.ofDays(2)));
        GuideCache timedGuide = new GuideCache(Clock.fixed(NOW, ZoneOffset.UTC), () -> true,
                System::nanoTime, Duration.ofMillis(500), Duration.ofMillis(900));
        serveSnapshot(timedGuide, exchange -> sendChunks(exchange, 0, 35, 50));
        assertFailedTransferKeepsSnapshot("Guide download exceeded the total deadline");
    }

    private static void sendChunks(HttpExchange exchange, long contentLength, int chunks, long pauseMillis)
            throws IOException {
        try {
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, contentLength);
            for (int sent = 0; sent < chunks; sent++) {
                if (sent > 0) {
                    Thread.sleep(pauseMillis);
                }
                exchange.getResponseBody().write('x');
                exchange.getResponseBody().flush();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }

    private void assertFailedTransferKeepsSnapshot(String reason) throws IOException {
        assertEquals("old", read(cached(SNAPSHOT)));
        assertEquals("old", read(output.resolve("guide/llms-full.txt")));
        assertTrue(log.all(), log.all().contains(reason));
        assertTrue(read(failureMarker(SNAPSHOT)).contains(reason));
        try (Stream<Path> files = Files.list(cached(SNAPSHOT).getParent())) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    public void testRefreshSweepsOnlyExpiredGuideTemporaryFiles() throws IOException {
        Path directory = Files.createDirectories(cached(RELEASE).getParent());
        Path download = Files.createFile(directory.resolve("guide-stale.tmp"));
        Path marker = Files.createFile(directory.resolve("guide-failure-stale.tmp"));
        Path fresh = Files.createFile(directory.resolve("guide-fresh.tmp"));
        Path other = Files.createFile(directory.resolve("unrelated.tmp"));
        FileTime expired = FileTime.from(NOW.minus(Duration.ofHours(2)));
        for (Path path : new Path[] {download, marker, other}) {
            Files.setLastModifiedTime(path, expired);
        }
        Files.setLastModifiedTime(fresh, FileTime.from(NOW.minus(Duration.ofHours(1))));
        textReply(RELEASE, "new");
        run(RELEASE, false, false);
        assertEquals("new", read(cached(RELEASE)));
        assertFalse(Files.exists(download));
        assertFalse(Files.exists(marker));
        assertTrue(Files.exists(fresh));
        assertTrue(Files.exists(other));
    }

    private void textReply(String version, String body) {
        server.on("GET", route(version), 200, body,
                Collections.singletonMap("Content-Type", "Text/Markdown; charset=UTF-8"));
    }

    private void serveSnapshot(HttpHandler handler) throws IOException {
        serveSnapshot(guide, handler);
    }

    private void serveSnapshot(GuideCache cache, HttpHandler handler) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(route(SNAPSHOT), handler);
        http.start();
        try {
            cache.copyGuide(repository, output, SNAPSHOT, "http://127.0.0.1:" + http.getAddress().getPort(),
                    false, false, log);
        } finally {
            http.stop(0);
        }
    }

    private void assertFetchedSnapshot() throws IOException {
        assertEquals(1, server.requests().size());
        assertEquals(route(SNAPSHOT), server.requests().get(0).path);
        assertEquals("new", read(cached(SNAPSHOT)));
        assertEquals(NOW, Files.getLastModifiedTime(cached(SNAPSHOT)).toInstant());
        assertEquals("new", read(output.resolve("guide/llms-full.txt")));
    }

    private void run(String version, boolean offline, boolean updateSnapshots) {
        guide.copyGuide(repository, output, version, server.baseUrl() + "/", offline, updateSnapshots, log);
    }

    private void runAt(Instant time, String version, boolean offline, boolean updateSnapshots) {
        new GuideCache(Clock.fixed(time, ZoneOffset.UTC))
                .copyGuide(repository, output, version, server.baseUrl(), offline, updateSnapshots, log);
    }

    private long logCount(String level) {
        return log.lines().stream().filter(line -> line.startsWith(level + " ")).count();
    }

    private Path failureMarker(String version) {
        return cached(version).resolveSibling("llms-full.txt.failure");
    }

    private void seed(String version, Instant mtime) throws IOException {
        Path file = cached(version);
        Files.createDirectories(file.getParent());
        Files.write(file, "old".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(file, FileTime.from(mtime));
    }

    private Path cached(String version) {
        return repository.resolve(".cache/ultitools-docs/" + version + "/llms-full.txt");
    }

    private static String route(String version) {
        return "/v" + version + "/llms-full.txt";
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
