package com.ultikits.ulticloud;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import junit.framework.AssertionFailedError;
import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** The copied contract export matches its MANIFEST.json byte for byte. */
public class ContractSyncTest extends TestCase {

    public void testOfflineSyncScript() throws Exception {
        // Keep the Maven tests portable on systems without the script's prerequisites.
        if (!new File("/bin/bash").canExecute() || !new File("/usr/bin/python3").canExecute()) {
            return;
        }
        File log = new File("target/test-sync-contract.log");
        Process script = new ProcessBuilder("bash", "scripts/test-sync-contract.sh")
                .redirectErrorStream(true).redirectOutput(log).start();
        int status = script.waitFor();
        assertEquals(new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8), 0, status);
    }

    private JSONObject files() throws Exception {
        File manifest = new File(StubServer.contractRoot(), "MANIFEST.json");
        JSONObject m = JSONUtil.parseObj(new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
        assertEquals("1.1.0", m.getStr("contractVersion"));
        assertEquals("12e8d561ce14d7c5b9f4ee197dd7014dfa62921951157018809140eacbc46c17",
                UltiCloudClient.sha256Hex(Files.readAllBytes(manifest.toPath())));
        return m.getJSONObject("files");
    }

    public void testEveryCopiedFileMatchesTheManifest() throws Exception {
        JSONObject files = files();
        assertTrue(files.size() > 200);
        for (String path : files.keySet()) {
            assertFileMatchesManifest(StubServer.contractRoot().toPath(), files, path);
        }
    }

    private static void assertFileMatchesManifest(Path root, JSONObject files, String path) throws Exception {
        byte[] bytes = Files.readAllBytes(root.resolve(path));
        assertEquals(path, files.getStr(path), UltiCloudClient.sha256Hex(bytes));
    }

    public void testNoFileOutsideTheManifest() throws Exception {
        // The copied directory holds exactly the manifest's files plus MANIFEST.json itself (#5).
        java.util.Set<String> expected = new java.util.TreeSet<String>(files().keySet());
        expected.add("MANIFEST.json");
        java.util.Set<String> onDisk = new java.util.TreeSet<String>();
        final java.nio.file.Path root = StubServer.contractRoot().toPath();
        java.util.Iterator<java.nio.file.Path> it = Files.walk(root).iterator();
        while (it.hasNext()) {
            java.nio.file.Path f = it.next();
            if (Files.isRegularFile(f)) {
                onDisk.add(root.relativize(f).toString().replace(File.separatorChar, '/'));
            }
        }
        assertEquals(expected, onDisk);
    }

    public void testControlAOneByteChangeIsDetected() throws Exception {
        JSONObject files = files();
        String path = "DEVELOPER-CLIENT.md";
        Path copied = Files.createTempDirectory("contract-sync-test");
        try {
            Path file = Files.copy(StubServer.contractRoot().toPath().resolve(path), copied.resolve(path));
            assertFileMatchesManifest(copied, files, path);
            byte[] bytes = Files.readAllBytes(file);
            bytes[0] ^= 1;
            Files.write(file, bytes);
            try {
                assertFileMatchesManifest(copied, files, path);
            } catch (AssertionFailedError failure) {
                assertTrue(failure.getMessage(), failure.getMessage().contains(path));
                return;
            }
            fail("The manifest verifier accepted the modified file: " + path);
        } finally {
            Files.deleteIfExists(copied.resolve(path));
            Files.delete(copied);
        }
    }
}
