package com.ultikits.docs;

import org.apache.maven.plugin.logging.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.util.regex.Pattern;

/** Best-effort, version-keyed cache of the full English guide. */
public final class GuideCache {
    private static final String GUIDE = "llms-full.txt";
    private static final Duration SNAPSHOT_TTL = Duration.ofHours(24);
    private static final Pattern VERSION_SEGMENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+\\-]*");

    private final Clock clock;

    public GuideCache(Clock clock) {
        this.clock = clock;
    }

    /** Copies a cached or downloaded guide. Failure to fetch the guide never fails the build. */
    public void copyGuide(Path repository, Path output, String version, String site,
                          boolean offline, boolean updateSnapshots, Log log) {
        if (!VERSION_SEGMENT.matcher(version).matches()) {
            log.warn("Cannot fetch the UltiTools guide: invalid framework version");
            return;
        }
        Path cached = repository.resolve(".cache/ultitools-docs").resolve(version).resolve(GUIDE);
        try {
            boolean exists = Files.isRegularFile(cached);
            if (offline && !exists) {
                log.warn("Maven is offline and there is no cached UltiTools guide for " + version);
                return;
            }
            if (!offline && (!exists || needsRefresh(cached, version, updateSnapshots))) {
                try {
                    download(site, version, cached);
                } catch (IOException | IllegalArgumentException e) {
                    log.warn("Could not download the UltiTools guide for " + version + ": " + e.getMessage()
                            + (exists ? "; using the cached guide" : ""));
                    if (!exists) {
                        return;
                    }
                }
            }
            copyCachedGuide(cached, output);
        } catch (IOException e) {
            log.warn("Could not use the cached UltiTools guide for " + version + ": " + e.getMessage());
        }
    }

    private static void copyCachedGuide(Path cached, Path output) throws IOException {
        // 先复制到输出树之外；读取缓存失败时，输出树里不会留下部分指南。
        Path parent = Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        Path temporary = Files.createTempFile(parent, "guide-", ".tmp");
        try {
            Files.copy(cached, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, DocsFiles.destination(output, "guide/" + GUIDE),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private boolean needsRefresh(Path file, String version, boolean updateSnapshots) throws IOException {
        return version.endsWith("-SNAPSHOT") && (updateSnapshots
                || Files.getLastModifiedTime(file).toInstant().isBefore(clock.instant().minus(SNAPSHOT_TTL)));
    }

    private void download(String site, String version, Path cached) throws IOException {
        URI base = URI.create(site);
        if ((!"https".equalsIgnoreCase(base.getScheme()) && !"http".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null) {
            throw new IOException("docsSiteUrl must be an HTTP(S) base URL without credentials, query or fragment");
        }
        String path = "/v" + version + "/" + GUIDE;
        HttpURLConnection request = (HttpURLConnection) URI.create(site.replaceFirst("/+$", "") + path)
                .toURL().openConnection();
        request.setConnectTimeout(3000);
        request.setReadTimeout(5000);
        request.setInstanceFollowRedirects(false);
        try {
            int status = request.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status + " for " + path);
            }
            Files.createDirectories(cached.getParent());
            Path temporary = Files.createTempFile(cached.getParent(), "guide-", ".tmp");
            try {
                try (InputStream in = request.getInputStream()) {
                    long bytes = Files.copy(in, temporary, StandardCopyOption.REPLACE_EXISTING);
                    long expected = request.getContentLengthLong();
                    if (bytes == 0 || (expected >= 0 && bytes != expected)) {
                        throw new IOException("Incomplete guide response");
                    }
                }
                Files.setLastModifiedTime(temporary, FileTime.from(clock.instant()));
                try {
                    Files.move(temporary, cached, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, cached, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } finally {
            request.disconnect();
        }
    }
}
