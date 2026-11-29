package com.ultikits.docs;

import org.apache.maven.plugin.logging.Log;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** Resolves output paths within the build's documentation tree. */
public final class DocsFiles {
    private DocsFiles() {
    }

    @FunctionalInterface
    public interface OutputWriter {
        void write(Path directory) throws IOException;
    }

    /** 完整生成后替换输出目录；未解析到框架时传入 null，仅移除旧输出。 */
    public static void refreshOutput(Path output, OutputWriter writer, Log log) throws IOException {
        Path destination = output.toAbsolutePath().normalize();
        if (writer == null && Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path parent = Files.createDirectories(destination.getParent());
        Path workspace = Files.createTempDirectory(parent, ".ultitools-docs-");
        Path previous = workspace.resolve("previous");
        boolean keepBackup = false;
        try {
            Path staged = null;
            if (writer != null) {
                staged = Files.createDirectory(workspace.resolve("next"));
                writer.write(staged);
            }
            boolean hadOutput = !Files.notExists(destination, LinkOption.NOFOLLOW_LINKS);
            if (hadOutput) {
                if (!Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Not a documentation directory: " + destination);
                }
                Files.move(destination, previous, StandardCopyOption.ATOMIC_MOVE);
            }
            if (staged != null) {
                try {
                    Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException failure) {
                    if (hadOutput) {
                        try {
                            Files.move(previous, destination, StandardCopyOption.ATOMIC_MOVE);
                        } catch (IOException rollbackFailure) {
                            keepBackup = true;
                            log.warn("Could not restore the previous UltiTools docs; backup kept at " + previous,
                                    rollbackFailure);
                        }
                    }
                    throw failure;
                }
            }
        } finally {
            if (!keepBackup) {
                try {
                    deleteTree(workspace);
                } catch (IOException e) {
                    log.warn("Could not clean up the UltiTools docs workspace " + workspace + ": " + e.getMessage());
                }
            }
        }
    }

    private static void deleteTree(Path directory) throws IOException {
        // 默认不跟随符号链接；旧目录内的链接仅删除链接本身。
        Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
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
