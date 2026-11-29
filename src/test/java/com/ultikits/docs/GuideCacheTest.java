package com.ultikits.docs;

import com.ultikits.ulticloud.RecordingLog;
import com.ultikits.ulticloud.StubServer;
import junit.framework.TestCase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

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
        server.on("GET", route(SNAPSHOT), 200, "new");
        run(SNAPSHOT, false, false);
        assertFetchedSnapshot();
        run(SNAPSHOT, false, false);
        assertEquals(1, server.requests().size());
    }

    public void testUpdateSnapshotsRefreshesFreshSnapshot() throws IOException {
        seed(SNAPSHOT, NOW);
        server.on("GET", route(SNAPSHOT), 200, "new");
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
