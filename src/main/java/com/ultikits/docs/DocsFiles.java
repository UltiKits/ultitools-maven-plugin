package com.ultikits.docs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Resolves output paths within the build's documentation tree. */
public final class DocsFiles {
    private DocsFiles() {
    }

    /** Creates parent directories without following symlinks inside the documentation tree. */
    public static Path destination(Path root, String relative) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(relative).normalize();
        if (!target.startsWith(base) || target.equals(base)) {
            throw new IOException("Documentation path is outside the output directory");
        }
        Files.createDirectories(base.getParent());
        ensureDirectory(base);
        Path dir = base;
        for (Path segment : base.relativize(target)) {
            dir = dir.resolve(segment);
            if (!dir.equals(target)) {
                ensureDirectory(dir);
            }
        }
        return target;
    }

    private static void ensureDirectory(Path directory) throws IOException {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(directory);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a documentation directory: " + directory);
        }
    }
}
