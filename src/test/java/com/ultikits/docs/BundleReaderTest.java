package com.ultikits.docs;

import junit.framework.TestCase;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

public class BundleReaderTest extends TestCase {
    private static final String PREFIX = "META-INF/ultitools-docs/";
    private static final byte[] CONTENT = {0, -1, 13, 10};
    private Path folder;

    @Override
    protected void setUp() throws IOException {
        folder = Files.createTempDirectory("docs-bundle-test");
    }

    @Override
    protected void tearDown() throws IOException {
        deleteTree(folder);
    }

    public void testCopiesOnlyListedFilesAndPreservesBytes() throws IOException {
        String index = index("1", "\"index.json\",\"migration/migrations.json\"");
        Path jar = jar(index, "migration/migrations.json", "not-listed.txt");
        Path output = folder.resolve("output");
        try (BundleReader reader = BundleReader.open(jar).get()) {
            reader.copyTo(output);
            assertFalse(reader.openFile("not-listed.txt").isPresent());
            try (InputStream in = reader.openFile("migration/migrations.json").get()) {
                assertEquals(0, in.read());
            }
        }
        assertTrue(Arrays.equals(CONTENT, Files.readAllBytes(output.resolve("migration/migrations.json"))));
        assertEquals(index, new String(Files.readAllBytes(output.resolve("index.json")), StandardCharsets.UTF_8));
        assertFalse(Files.exists(output.resolve("not-listed.txt")));
    }

    public void testNoIndexIsNotAnError() throws IOException {
        assertFalse(BundleReader.open(jar(null, "README.md")).isPresent());
    }

    public void testUnsupportedFormatAndStringVersionAreRejected() throws IOException {
        for (String format : Arrays.asList("2", "1.5", "\"1\"")) {
            assertInvalid(index(format, "\"index.json\""), "formatVersion");
        }
    }

    public void testBadIndexEntriesRejectTheBundleBeforeExtraction() throws IOException {
        for (String path : Arrays.asList("../outside", "/absolute", "C:/absolute", "a/../outside", "a/./b",
                "a//b", "a\\\\b", "a/", "bad..md")) {
            assertInvalid(index("1", "\"index.json\",\"" + path + "\""), "path");
        }
        assertInvalid(index("1", "\"index.json\",\"index.json\""), "Duplicate");
        assertInvalid(index("1", "\"index.json\",\"missing.md\""), "missing");
        assertInvalid(index("1", ""), "include index.json");
    }

    private void assertInvalid(String index, String expected) throws IOException {
        try (BundleReader ignored = BundleReader.open(jar(index)).get()) {
            fail("Expected an invalid bundle: " + index);
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(expected));
        }
    }

    private static String index(String format, String paths) {
        return "  {\n\"frameworkVersion\":\"7.1.0-SNAPSHOT\",\"formatVersion\":" + format
                + ",\"files\":[" + paths + "]}\r\n";
    }

    private Path jar(String index, String... files) throws IOException {
        Path artifact = Files.createTempFile(folder, "bundle-", ".jar");
        Map<String, byte[]> entries = new HashMap<>();
        if (index != null) {
            entries.put("index.json", index.getBytes(StandardCharsets.UTF_8));
        }
        for (String file : files) {
            entries.put(file, CONTENT);
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(artifact))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(PREFIX + entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return artifact;
    }

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(path);
            }
        }
    }
}
