package com.ultikits.docs;

import junit.framework.TestCase;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugin.logging.SystemStreamLog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

public class DocsFilesTest extends TestCase {
    private final Log log = new SystemStreamLog();
    private Path target;
    private Path output;

    @Override
    protected void setUp() throws IOException {
        target = Files.createTempDirectory("docs-output-test");
        output = Files.createDirectory(target.resolve("ultitools-docs"));
        Files.write(output.resolve("VERSION"), new byte[]{1});
    }

    @Override
    protected void tearDown() throws IOException {
        try (Stream<Path> files = Files.walk(target)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                Files.delete(path);
            }
        }
    }

    public void testGenerationFailureKeepsPreviousOutput() throws IOException {
        IOException generationError = new IOException("generation failed");
        try {
            DocsFiles.refreshOutput(output, staged -> {
                Files.write(staged.resolve("partial.md"), new byte[]{2});
                throw generationError;
            }, log);
            fail("Expected generation to fail");
        } catch (IOException e) {
            assertSame(generationError, e);
        }
        assertPreviousOutputRetained();
    }

    public void testPromotionFailureRestoresPreviousOutput() throws IOException {
        try {
            DocsFiles.refreshOutput(output, staged -> Files.delete(staged), log);
            fail("Expected promotion to fail");
        } catch (NoSuchFileException expected) {
            assertPreviousOutputRetained();
        }
    }

    public void testNoFrameworkClearsPreviousOutput() throws IOException {
        DocsFiles.refreshOutput(output, null, log);
        try (Stream<Path> children = Files.list(target)) {
            assertEquals(0, children.count());
        }
    }

    private void assertPreviousOutputRetained() throws IOException {
        assertEquals(1, Files.readAllBytes(output.resolve("VERSION"))[0]);
        assertFalse(Files.exists(output.resolve("partial.md")));
        try (Stream<Path> children = Files.list(target)) {
            assertEquals(1, children.count());
        }
    }
}
