package com.ultikits.docs;

import com.ultikits.UltiToolsDocsMojo;
import com.ultikits.ulticloud.RecordingLog;
import junit.framework.TestCase;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.artifact.repository.MavenArtifactRepository;
import org.apache.maven.artifact.repository.layout.DefaultRepositoryLayout;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.apache.maven.settings.Settings;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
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

    public void testFutureFormatCopiesAllBundleFilesAndWarnsForFrameworkAndTestkit() throws Exception {
        String futureIndex = " {\n\"formatVersion\":2,\"files\":{\"newShape\":true}}\r\n";
        Path framework = jar(futureIndex, "migration/", "migration/migrations.json", "unlisted.bin", "empty/");
        Path testkit = jar(futureIndex, "testkit-only.md");
        MavenProject project = new MavenProject();
        project.setArtifacts(new LinkedHashSet<>(Arrays.asList(
                dependency("UltiTools-API", framework), dependency("ultitools-testkit", testkit))));
        UltiToolsDocsMojo mojo = new UltiToolsDocsMojo();
        RecordingLog log = new RecordingLog();
        mojo.setLog(log);
        setParameter(mojo, "project", project);
        setParameter(mojo, "buildDirectory", folder.toFile());
        mojo.execute();

        Path output = folder.resolve("ultitools-docs");
        assertTrue(log.all(), Files.isRegularFile(output.resolve("unlisted.bin")));
        assertTrue(Arrays.equals(CONTENT, Files.readAllBytes(output.resolve("unlisted.bin"))));
        assertTrue(Arrays.equals(CONTENT, Files.readAllBytes(output.resolve("migration/migrations.json"))));
        assertTrue(Arrays.equals(CONTENT, Files.readAllBytes(output.resolve("testkit/testkit-only.md"))));
        assertEquals(futureIndex, new String(Files.readAllBytes(output.resolve("index.json")), StandardCharsets.UTF_8));
        assertEquals(futureIndex, new String(Files.readAllBytes(output.resolve("testkit/index.json")), StandardCharsets.UTF_8));
        assertEquals("7.1.0-SNAPSHOT\n", new String(Files.readAllBytes(output.resolve("VERSION")), StandardCharsets.UTF_8));
        assertFalse(Files.exists(output.resolve("empty")));
        assertEquals(log.all(), 2, log.lines().size());
        for (String warning : log.lines()) {
            assertTrue(warning, warning.startsWith("WARN "));
            assertTrue(warning, warning.contains("formatVersion 2"));
            assertTrue(warning, warning.contains("supports 1"));
            assertTrue(warning, warning.contains("Upgrade"));
        }
        assertTrue(log.all().contains("UltiTools-API:7.1.0-SNAPSHOT"));
        assertTrue(log.all().contains("ultitools-testkit:7.1.0-SNAPSHOT"));
    }

    public void testFutureFormatRejectsUnsafeJarEntries() throws IOException {
        for (String path : Arrays.asList("../x", "/absolute", "C:/absolute", "nested/../x", "../invalid-directory/")) {
            assertInvalid(jar(index("2", "\"index.json\""), path), "path");
        }
    }

    public void testRejectsReservedOutputRootsAndWindowsDeviceNames() throws IOException {
        for (String path : Arrays.asList("VERSION", "version/other", "Guide/llms-full.txt", "testkit",
                "nested/CON.md", "PrN/example.md", "aux", "nested/NUL.txt", "COM1.md", "LPT9/file.md")) {
            for (String format : Arrays.asList("1", "2")) {
                assertInvalid(jar(index(format, "\"index.json\",\"" + path + "\""), path), "reserved");
            }
        }
    }

    public void testRejectsCaseOnlyDuplicatesAndFileDirectoryConflicts() throws IOException {
        for (String format : Arrays.asList("1", "2")) {
            assertInvalid(twoPaths(format, "Page.md", "page.md"), "Duplicate");
            assertInvalid(twoPaths(format, "page", "page/child.md"), "conflicts with a directory");
            assertInvalid(twoPaths(format, "PAGE", "page/child.md"), "conflicts with a directory");
        }
    }

    public void testDocsWarnsOnVersionMismatchAndStillExtracts() throws Exception {
        Path artifact = jar(index("1", "\"index.json\",\"page.md\"").replace("7.1.0-SNAPSHOT", "7.0.0"), "page.md");
        RecordingLog log = new RecordingLog();
        docs(artifact, folder, null, log).execute();
        assertTrue(Files.isRegularFile(folder.resolve("ultitools-docs/page.md")));
        assertEquals(log.all(), 1, log.lines().size());
        assertTrue(log.all(), log.all().contains("WARN ") && log.all().contains("frameworkVersion 7.0.0")
                && log.all().contains("7.1.0-SNAPSHOT"));
    }

    public void testOfflineCacheMissWarnsOncePerMavenSession() throws Exception {
        Path artifact = jar(index("1", "\"index.json\""));
        RecordingLog log = new RecordingLog();
        MavenSession first = offlineSession();
        docs(artifact, folder.resolve("first"), first, log).execute();
        docs(artifact, folder.resolve("second"), first.clone(), log).execute();
        assertEquals(log.all(), 1, log.lines().size());
        docs(artifact, folder.resolve("third"), offlineSession(), log).execute();
        assertEquals(log.all(), 2, log.lines().size());
        assertTrue(log.all(), log.lines().stream().allMatch(line -> line.startsWith("WARN Maven is offline")));
    }

    public void testOfflineCacheMissWarnsOncePerVersion() throws Exception {
        MavenSession session = offlineSession();
        RecordingLog log = new RecordingLog();
        String index = index("1", "\"index.json\"");
        Path first = jar(index);
        Path second = jar(index.replace("7.1.0-SNAPSHOT", "7.2.0"));
        for (int i = 0; i < 2; i++) {
            docs(first, folder.resolve("first"), session, log).execute();
            Artifact release = dependency("UltiTools-API", second);
            release.setVersion("7.2.0");
            docs(release, folder.resolve("second"), session.clone(), log).execute();
        }
        assertEquals(log.all(), 2, log.lines().size());
        assertTrue(log.all(), log.lines().get(0).endsWith("guide for 7.1.0-SNAPSHOT"));
        assertTrue(log.all(), log.lines().get(1).endsWith("guide for 7.2.0"));
    }

    public void testOfflineWarningSurvivesPluginContextReplacement() throws Exception {
        MavenSession original = offlineSession();
        MavenProject root = original.getTopLevelProject();
        MavenSession session = new MavenSession(null, original.getRequest(), original.getResult(), root) {
            @Override
            public Map<String, Object> getPluginContext(PluginDescriptor plugin, MavenProject project) {
                // Maven 3.8.7 can replace the context during parallel initialization.
                return new HashMap<>();
            }
        };
        session.setProjects(Collections.singletonList(root));
        Path artifact = jar(index("1", "\"index.json\""));
        RecordingLog log = new RecordingLog();
        docs(artifact, folder.resolve("first"), session, log).execute();
        docs(artifact, folder.resolve("second"), session.clone(), log).execute();
        assertEquals(log.all(), 1, log.lines().size());
    }

    private Path twoPaths(String format, String first, String second) throws IOException {
        return jar(index(format, "\"index.json\",\"" + first + "\",\"" + second + "\""), first, second);
    }

    private MavenSession offlineSession() {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        request.setOffline(true);
        request.setLocalRepository(new MavenArtifactRepository("local", folder.resolve("repo").toUri().toString(),
                new DefaultRepositoryLayout(), null, null));
        MavenProject topLevel = new MavenProject();
        topLevel.setExecutionRoot(true);
        MavenSession session = new MavenSession(null, request, new DefaultMavenExecutionResult(), topLevel);
        session.setProjects(Collections.singletonList(topLevel));
        return session;
    }

    private static UltiToolsDocsMojo docs(Path artifact, Path build, MavenSession session, RecordingLog log)
            throws ReflectiveOperationException {
        return docs(dependency("UltiTools-API", artifact), build, session, log);
    }

    private static UltiToolsDocsMojo docs(Artifact artifact, Path build, MavenSession session, RecordingLog log)
            throws ReflectiveOperationException {
        MavenProject project = new MavenProject();
        project.setArtifacts(Collections.singleton(artifact));
        UltiToolsDocsMojo mojo = new UltiToolsDocsMojo();
        mojo.setLog(log);
        setParameter(mojo, "project", project);
        setParameter(mojo, "buildDirectory", build.toFile());
        if (session != null) {
            setParameter(mojo, "session", session);
            setParameter(mojo, "settings", new Settings());
            setParameter(mojo, "downloadGuide", true);
        }
        return mojo;
    }

    public void testInvalidFormatVersionsAreRejected() throws IOException {
        for (String format : Arrays.asList("0", "-1", "1.5", "2.5", "\"1\"", "null", "true")) {
            assertInvalid(index(format, "\"index.json\""), "formatVersion");
        }
        assertInvalid("{\"frameworkVersion\":\"7.1.0-SNAPSHOT\",\"files\":[\"index.json\"]}", "formatVersion");
    }

    private static Artifact dependency(String artifactId, Path jar) {
        Artifact artifact = new DefaultArtifact("com.ultikits", artifactId, "7.1.0-SNAPSHOT", "test", "jar", null,
                new DefaultArtifactHandler("jar"));
        artifact.setFile(jar.toFile());
        return artifact;
    }

    private static void setParameter(UltiToolsDocsMojo mojo, String name, Object value) throws ReflectiveOperationException {
        Field field = UltiToolsDocsMojo.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(mojo, value);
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
        assertInvalid(jar(index), expected);
    }

    private void assertInvalid(Path artifact, String expected) throws IOException {
        try (BundleReader ignored = BundleReader.open(artifact).get()) {
            fail("Expected an invalid bundle: " + artifact);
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
