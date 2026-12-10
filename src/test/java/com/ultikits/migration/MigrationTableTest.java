package com.ultikits.migration;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import junit.framework.TestCase;
import org.apache.maven.plugin.descriptor.PluginDescriptorBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class MigrationTableTest extends TestCase {
    public void testRejectsUnknownOrNonNumericFormat() throws IOException {
        for (Object format : new Object[] {2, 0, 1.5, "1"}) {
            assertInvalid(table(row()).set("formatVersion", format), "formatVersion");
        }
    }

    public void testRequiresFieldsOnTypeRows() throws IOException {
        for (String name : row().keySet()) {
            JSONObject incomplete = row();
            incomplete.remove(name);
            assertInvalid(table(incomplete), "row 1: Missing or invalid " + name);
        }
    }

    public void testReadsClassAndAnnotationRowsButSkipsOtherKinds() throws IOException {
        List<MigrationTable.Entry> rows = read(table(row(), row().set("kind", "annotation").set("severity", "deprecated"),
                JSONUtil.createObj().set("kind", "method"), JSONUtil.createObj().set("kind", "config-key")));
        assertEquals(2, rows.size());
        MigrationTable.Entry removed = rows.get(0);
        assertEquals("old.framework.OldType", removed.qualifiedName);
        assertEquals("OldType", removed.simpleName);
        assertEquals("Use NewType", removed.replacement);
        assertEquals("7.1.0", removed.since);
        assertEquals("migration/api.md#type", removed.anchor);
        assertFalse(removed.annotation);
        assertTrue(removed.removed);
        assertTrue(rows.get(1).annotation);
        assertFalse(rows.get(1).removed);
    }

    public void testRejectsUnexpectedSeverity() throws IOException {
        assertInvalid(table(row().set("severity", "unknown")), "Invalid severity");
    }

    public void testRejectsInconsistentOldSimpleName() throws IOException {
        assertInvalid(table(row().set("oldSimpleName", "DifferentType")), "row 1: oldSimpleName");
    }

    public void testCheckMigrationDescriptorDeclaresThreadSafety() throws Exception {
        try (Reader descriptor = new InputStreamReader(getClass().getResourceAsStream("/META-INF/maven/plugin.xml"),
                StandardCharsets.UTF_8)) {
            assertTrue(new PluginDescriptorBuilder().build(descriptor).getMojo("check-migration").isThreadSafe());
        }
    }

    private static JSONObject row() {
        return JSONUtil.createObj().set("kind", "class").set("severity", "removed")
                .set("oldQualifiedName", "old.framework.OldType").set("oldSimpleName", "OldType")
                .set("replacement", "Use NewType").set("since", "7.1.0").set("migrationAnchor", "migration/api.md#type");
    }

    private static JSONObject table(JSONObject... rows) {
        return JSONUtil.createObj().set("formatVersion", 1).set("migrations", JSONUtil.parseArray(rows));
    }

    private static List<MigrationTable.Entry> read(JSONObject table) throws IOException {
        return MigrationTable.read(new ByteArrayInputStream(table.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static void assertInvalid(JSONObject table, String message) throws IOException {
        try {
            read(table);
            fail("Expected invalid migration table: " + table);
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(message));
        }
    }
}
