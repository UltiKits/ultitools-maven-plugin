package com.ultikits.migration;

import cn.hutool.core.io.IoUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Reads the migration format independently of the documentation bundle index format. */
public final class MigrationTable {
    public static final String BUNDLE_PATH = "migration/migrations.json";

    private MigrationTable() {
    }

    public static List<Entry> read(InputStream input) throws IOException {
        JSONObject table;
        try {
            table = JSONUtil.parseObj(IoUtil.read(input, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("Invalid migration table JSON", e);
        }
        Object format = table.get("formatVersion");
        if (!(format instanceof Number) || new BigDecimal(format.toString()).compareTo(BigDecimal.ONE) != 0) {
            throw new IOException("Unsupported migration table formatVersion (expected 1)");
        }
        Object migrations = table.get("migrations");
        if (!(migrations instanceof JSONArray)) {
            throw new IOException("Invalid migrations array");
        }
        List<Entry> entries = new ArrayList<>();
        int rowNumber = 0;
        for (Object value : (JSONArray) migrations) {
            rowNumber++;
            if (!(value instanceof JSONObject)) {
                throw new IOException("Invalid migration table row " + rowNumber);
            }
            JSONObject row = (JSONObject) value;
            try {
                String kind = field(row, "kind");
                if (!"class".equals(kind) && !"annotation".equals(kind)) {
                    continue;
                }
                String severity = field(row, "severity");
                if (!"removed".equals(severity) && !"deprecated".equals(severity)) {
                    throw new IOException("Invalid severity");
                }
                String qualifiedName = field(row, "oldQualifiedName");
                String simpleName = field(row, "oldSimpleName");
                if (!simpleName.equals(qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1))) {
                    throw new IOException("oldSimpleName does not match the last segment of oldQualifiedName");
                }
                entries.add(new Entry(qualifiedName, simpleName,
                        "annotation".equals(kind), "removed".equals(severity), field(row, "replacement"),
                        field(row, "since"), field(row, "migrationAnchor")));
            } catch (IOException e) {
                throw new IOException("Invalid migration table row " + rowNumber + ": " + e.getMessage(), e);
            }
        }
        return entries;
    }

    private static String field(JSONObject row, String name) throws IOException {
        Object value = row.get(name);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IOException("Missing or invalid " + name);
        }
        return (String) value;
    }

    public static final class Entry {
        public final String qualifiedName;
        public final String simpleName;
        public final boolean annotation;
        public final boolean removed;
        public final String replacement;
        public final String since;
        public final String anchor;

        Entry(String qualifiedName, String simpleName, boolean annotation, boolean removed,
              String replacement, String since, String anchor) {
            this.qualifiedName = qualifiedName;
            this.simpleName = simpleName;
            this.annotation = annotation;
            this.removed = removed;
            this.replacement = replacement;
            this.since = since;
            this.anchor = anchor;
        }
    }
}
