package com.ultikits.docs;

import cn.hutool.core.io.IoUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Reads documentation bundle files without loading JAR classes. */
public final class BundleReader implements AutoCloseable {
    private static final String PREFIX = "META-INF/ultitools-docs/";
    private static final String INDEX = "index.json";
    private static final BigDecimal SUPPORTED_FORMAT = BigDecimal.ONE;
    private static final String SEGMENT = "[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*";
    private static final Pattern RELATIVE_FILE = Pattern.compile(SEGMENT + "(?:/" + SEGMENT + ")*");

    private final JarFile jar;
    private final Set<String> files;
    private final BigDecimal formatVersion;

    private BundleReader(JarFile jar, Set<String> files, BigDecimal formatVersion) {
        this.jar = jar;
        this.files = Collections.unmodifiableSet(files);
        this.formatVersion = formatVersion;
    }

    /** Returns empty for a JAR without an index. The caller owns any returned reader. */
    public static Optional<BundleReader> open(Path artifact) throws IOException {
        JarFile jar = new JarFile(artifact.toFile(), false);
        boolean opened = false;
        try {
            JarEntry index = jar.getJarEntry(PREFIX + INDEX);
            if (index == null) {
                return Optional.empty();
            }
            JSONObject json = readIndex(jar, index);
            BigDecimal format = readFormatVersion(json);
            Set<String> files = format.compareTo(SUPPORTED_FORMAT) == 0
                    ? readListedFiles(jar, json) : readBundleEntries(jar);
            validateFileTree(files);
            opened = true;
            return Optional.of(new BundleReader(jar, files, format));
        } finally {
            if (!opened) {
                jar.close();
            }
        }
    }

    private static JSONObject readIndex(JarFile jar, JarEntry index) throws IOException {
        try (InputStream input = jar.getInputStream(index)) {
            return JSONUtil.parseObj(IoUtil.read(input, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("Invalid documentation bundle index", e);
        }
    }

    private static BigDecimal readFormatVersion(JSONObject json) throws IOException {
        Object format = json.get("formatVersion");
        if (format instanceof Number) {
            BigDecimal value = new BigDecimal(format.toString());
            if (value.compareTo(SUPPORTED_FORMAT) >= 0
                    && (value.scale() <= 0 || value.stripTrailingZeros().scale() <= 0)) {
                return value;
            }
        }
        throw new IOException("Invalid documentation bundle formatVersion (expected a positive integer)");
    }

    private static Set<String> readListedFiles(JarFile jar, JSONObject json) throws IOException {
        Object version = json.get("frameworkVersion");
        Object listed = json.get("files");
        if (!(version instanceof String) || ((String) version).isEmpty() || !(listed instanceof JSONArray)) {
            throw new IOException("Invalid documentation bundle frameworkVersion or files list");
        }
        Set<String> files = new LinkedHashSet<>();
        for (Object value : (JSONArray) listed) {
            String path = safePath(value);
            JarEntry entry = jar.getJarEntry(PREFIX + path);
            if (!files.add(path) || entry == null || entry.isDirectory()) {
                throw new IOException("Duplicate or missing documentation bundle file: " + path);
            }
        }
        if (!files.contains(INDEX)) {
            throw new IOException("Documentation bundle files list does not include index.json");
        }
        return files;
    }

    private static Set<String> readBundleEntries(JarFile jar) throws IOException {
        Set<String> files = new LinkedHashSet<>();
        for (Enumeration<JarEntry> entries = jar.entries(); entries.hasMoreElements(); ) {
            JarEntry entry = entries.nextElement();
            String name = entry.getName();
            if (!name.startsWith(PREFIX) || name.equals(PREFIX)) {
                continue;
            }
            if (entry.isDirectory()) {
                safePath(name.substring(PREFIX.length(), name.length() - 1));
            } else {
                String path = safePath(name.substring(PREFIX.length()));
                if (!files.add(path)) {
                    throw new IOException("Duplicate documentation bundle file: " + path);
                }
            }
        }
        return files;
    }

    private static String safePath(Object value) throws IOException {
        if (!(value instanceof String) || !RELATIVE_FILE.matcher((String) value).matches()) {
            throw new IOException("Unsafe or invalid documentation bundle path");
        }
        return (String) value;
    }

    private static void validateFileTree(Set<String> files) throws IOException {
        for (String file : files) {
            for (int slash = file.indexOf('/'); slash >= 0; slash = file.indexOf('/', slash + 1)) {
                if (files.contains(file.substring(0, slash))) {
                    throw new IOException("Documentation bundle file conflicts with a directory: " + file);
                }
            }
        }
    }

    /** Returns a compatibility warning when the bundle uses a newer index format. */
    public Optional<String> formatWarning() {
        if (formatVersion.compareTo(SUPPORTED_FORMAT) == 0) {
            return Optional.empty();
        }
        return Optional.of("JAR uses documentation bundle formatVersion " + formatVersion
                + "; this plugin supports " + SUPPORTED_FORMAT
                + ". Copying the documentation files as-is. Upgrade the Maven plugin for full support.");
    }

    /** Returns the exact bytes of a selected bundle file. Close the stream before closing this reader. */
    public Optional<InputStream> openFile(String relativePath) throws IOException {
        if (!files.contains(relativePath)) {
            return Optional.empty();
        }
        return Optional.of(jar.getInputStream(jar.getJarEntry(PREFIX + relativePath)));
    }

    /** Copies the selected files, including the original index, preserving paths and bytes. */
    public void copyTo(Path output) throws IOException {
        for (String path : files) {
            try (InputStream bytes = openFile(path).get()) {
                Files.copy(bytes, DocsFiles.destination(output, path), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Override
    public void close() throws IOException {
        jar.close();
    }
}
