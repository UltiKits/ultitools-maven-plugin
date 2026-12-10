package com.ultikits.docs;

import org.apache.maven.plugin.logging.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Best-effort, version-keyed cache of the full English guide. */
public final class GuideCache {
    private static final String GUIDE = "llms-full.txt";
    private static final String FAILURE_MARKER = GUIDE + ".failure";
    private static final Duration SNAPSHOT_TTL = Duration.ofHours(24);
    private static final Duration FAILURE_TTL = Duration.ofHours(24);
    private static final Duration TEMPORARY_TTL = Duration.ofHours(1);
    private static final Duration NO_PROGRESS_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(5);
    private static final Pattern VERSION_SEGMENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+\\-]*");
    private static final Pattern TEXT_MEDIA_TYPE = Pattern.compile("text/[a-z0-9!#$%&'*+.^_`|~-]+",
            Pattern.CASE_INSENSITIVE);

    private final Clock clock;
    private final BooleanSupplier warnOffline;
    private final LongSupplier nanoTime;
    private final long noProgressNanos;
    private final long totalNanos;

    public GuideCache(Clock clock) {
        this(clock, () -> true);
    }

    /**
     * Creates a guide cache with caller-controlled suppression of repeated offline cache-miss warnings.
     *
     * @param clock clock used for cache age and timestamps
     * @param warnOffline returns whether to log an offline cache miss when one occurs
     * @since 2.2.0
     */
    public GuideCache(Clock clock, BooleanSupplier warnOffline) {
        this(clock, warnOffline, System::nanoTime, NO_PROGRESS_TIMEOUT, DOWNLOAD_TIMEOUT);
    }

    GuideCache(Clock clock, BooleanSupplier warnOffline, LongSupplier nanoTime, Duration noProgress, Duration total) {
        this.clock = clock;
        this.warnOffline = warnOffline;
        this.nanoTime = nanoTime;
        this.noProgressNanos = noProgress.toNanos();
        this.totalNanos = total.toNanos();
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
                if (warnOffline.getAsBoolean()) {
                    log.warn("Maven is offline and there is no cached UltiTools guide for " + version);
                }
                return;
            }
            if (!offline && (!exists || needsRefresh(cached, version, updateSnapshots))) {
                exists = refreshGuide(cached, site, version, exists, updateSnapshots, log);
            }
            if (exists) {
                copyCachedGuide(cached, output);
            }
        } catch (IOException e) {
            log.warn("Could not use the cached UltiTools guide for " + version + ": " + e.getMessage());
        }
    }

    private boolean refreshGuide(Path cached, String site, String version, boolean hasGuide,
                                 boolean forceRetry, Log log) {
        sweepTemporaryFiles(cached.getParent(), log);
        Path marker = cached.resolveSibling(FAILURE_MARKER);
        String fallback = hasGuide ? "; using the cached guide" : "";
        String failure = forceRetry ? null : readRecentFailure(marker, log);
        if (failure != null) {
            log.debug("Skipping download of the UltiTools guide for " + version
                    + " after a recent failure: " + failure + fallback);
            return hasGuide;
        }

        try {
            download(site, version, cached);
        } catch (IOException | IllegalArgumentException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            try {
                recordFailure(marker, reason);
            } catch (IOException markerError) {
                log.debug("Could not record the UltiTools guide download failure", markerError);
            }
            log.warn("Could not download the UltiTools guide for " + version + ": " + reason + fallback);
            return hasGuide;
        }

        try {
            Files.deleteIfExists(marker);
        } catch (IOException e) {
            log.debug("Could not remove the UltiTools guide failure marker", e);
        }
        return true;
    }

    private void sweepTemporaryFiles(Path directory, Log log) {
        Instant cutoff = clock.instant().minus(TEMPORARY_TTL);
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(directory, "guide-*.tmp")) {
            for (Path path : paths) {
                try {
                    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                            && Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(path);
                    }
                } catch (IOException failure) {
                    log.debug("Could not clean up an abandoned UltiTools guide temporary file", failure);
                }
            }
        } catch (NoSuchFileException ignored) {
        } catch (IOException failure) {
            log.debug("Could not inspect the UltiTools guide cache for abandoned temporary files", failure);
        }
    }

    private String readRecentFailure(Path marker, Log log) {
        try {
            if (Files.getLastModifiedTime(marker).toInstant().isAfter(clock.instant().minus(FAILURE_TTL))) {
                return new String(Files.readAllBytes(marker), StandardCharsets.UTF_8);
            }
        } catch (NoSuchFileException ignored) {
            // 尚无失败记录，或另一次构建下载成功后已删除记录。
        } catch (IOException e) {
            log.debug("Could not read the UltiTools guide failure marker", e);
        }
        return null;
    }

    private void recordFailure(Path marker, String reason) throws IOException {
        Path parent = Files.createDirectories(marker.getParent());
        Path temporary = Files.createTempFile(parent, "guide-failure-", ".tmp");
        try {
            Files.write(temporary, reason.getBytes(StandardCharsets.UTF_8));
            Files.setLastModifiedTime(temporary, FileTime.from(clock.instant()));
            replaceCacheFile(temporary, marker);
        } finally {
            Files.deleteIfExists(temporary);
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
        URI url = URI.create(site.replaceFirst("/+$", "") + path);
        Files.createDirectories(cached.getParent());
        Path temporary = Files.createTempFile(cached.getParent(), "guide-", ".tmp");
        DownloadDeadline deadline = new DownloadDeadline();
        FutureTask<Void> transfer = new FutureTask<>(() -> {
            fetch(url, path, temporary, deadline);
            deadline.remainingNanos(nanoTime.getAsLong());
            return null;
        });
        Thread worker = new Thread(transfer, "ultitools-guide-download");
        worker.setDaemon(true);
        try {
            worker.start();
            deadline.await(transfer);
            Files.setLastModifiedTime(temporary, FileTime.from(clock.instant()));
            replaceCacheFile(temporary, cached);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Guide download interrupted", failure);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException("Could not read the guide response", cause);
        } finally {
            transfer.cancel(true);
            Files.deleteIfExists(temporary);
        }
    }

    private static void fetch(URI url, String path, Path temporary, DownloadDeadline deadline) throws IOException {
        HttpURLConnection request = (HttpURLConnection) url.toURL().openConnection();
        request.setConnectTimeout(3000);
        request.setReadTimeout(5000);
        request.setInstanceFollowRedirects(false);
        try {
            int status = request.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status + " for " + path);
            }
            String contentType = request.getContentType();
            if (contentType == null || !TEXT_MEDIA_TYPE.matcher(contentType.split(";", 2)[0].trim()).matches()) {
                throw new IOException("Guide response has a missing or non-text Content-Type");
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Guide download cancelled");
            }
            long bytes = 0;
            try (InputStream input = request.getInputStream();
                 OutputStream output = Files.newOutputStream(temporary, StandardOpenOption.WRITE,
                         StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1; ) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("Guide download cancelled");
                    }
                    if (count > 0) {
                        deadline.recordProgress();
                    }
                    output.write(buffer, 0, count);
                    bytes += count;
                }
            }
            long expected = request.getContentLengthLong();
            if (bytes == 0 || (expected >= 0 && bytes != expected)) {
                throw new IOException("Incomplete guide response");
            }
        } finally {
            request.disconnect();
        }
    }

    private final class DownloadDeadline {
        private final long startedNanos = nanoTime.getAsLong();
        private volatile long lastProgressNanos = startedNanos;

        private void recordProgress() throws IOException {
            long now = nanoTime.getAsLong();
            remainingNanos(now);
            lastProgressNanos = now;
        }

        private long remainingNanos(long now) throws IOException {
            long totalRemaining = totalNanos - (now - startedNanos);
            if (totalRemaining <= 0) {
                throw new IOException("Guide download exceeded the total deadline");
            }
            long progressRemaining = noProgressNanos - (now - lastProgressNanos);
            if (progressRemaining <= 0) {
                throw new IOException("Guide download made no progress before the idle deadline");
            }
            return Math.min(totalRemaining, progressRemaining);
        }

        private void await(FutureTask<Void> transfer) throws IOException, InterruptedException, ExecutionException {
            while (!transfer.isDone()) {
                try {
                    transfer.get(remainingNanos(nanoTime.getAsLong()), TimeUnit.NANOSECONDS);
                    return;
                } catch (TimeoutException ignored) {
                }
            }
            transfer.get();
        }
    }

    private static void replaceCacheFile(Path temporary, Path destination) throws IOException {
        try {
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
