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
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Reads only files listed in the documentation bundle index, without loading any JAR classes. */
public final class BundleReader implements AutoCloseable {
    private static final String PREFIX = "META-INF/ultitools-docs/";
    private static final String INDEX = "index.json";
    private static final String SEGMENT = "[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*";
    private static final Pattern RELATIVE_FILE = Pattern.compile(SEGMENT + "(?:/" + SEGMENT + ")*");

    private final JarFile jar;
    private final Set<String> files;

    private BundleReader(JarFile jar, Set<String> files) {
        this.jar = jar;
        this.files = Collections.unmodifiableSet(files);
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
            Set<String> files = readIndex(jar, index);
            opened = true;
            return Optional.of(new BundleReader(jar, files));
        } finally {
            if (!opened) {
                jar.close();
            }
        }
    }

    private static Set<String> readIndex(JarFile jar, JarEntry index) throws IOException {
        JSONObject json;
        try (InputStream input = jar.getInputStream(index)) {
            json = JSONUtil.parseObj(IoUtil.read(input, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException("Invalid documentation bundle index", e);
        }
        Object format = json.get("formatVersion");
        if (!(format instanceof Number) || new BigDecimal(format.toString()).compareTo(BigDecimal.ONE) != 0) {
            throw new IOException("Unsupported documentation bundle formatVersion (expected 1)");
        }
        Object version = json.get("frameworkVersion");
        Object listed = json.get("files");
        if (!(version instanceof String) || ((String) version).isEmpty() || !(listed instanceof JSONArray)) {
            throw new IOException("Invalid documentation bundle frameworkVersion or files list");
        }
        Set<String> files = new LinkedHashSet<>();
        for (Object value : (JSONArray) listed) {
            if (!(value instanceof String) || !RELATIVE_FILE.matcher((String) value).matches()) {
                throw new IOException("Unsafe or invalid documentation bundle path");
            }
            String path = (String) value;
            JarEntry entry = jar.getJarEntry(PREFIX + path);
            if (!files.add(path) || entry == null || entry.isDirectory()) {
                throw new IOException("Duplicate or missing documentation bundle file: " + path);
            }
        }
        if (!files.contains(INDEX)) {
            throw new IOException("Documentation bundle files list does not include index.json");
        }
        for (String file : files) {
            for (int slash = file.indexOf('/'); slash >= 0; slash = file.indexOf('/', slash + 1)) {
                if (files.contains(file.substring(0, slash))) {
                    throw new IOException("Documentation bundle file conflicts with a directory: " + file);
                }
            }
        }
        return files;
    }

    /** Returns the exact bytes of an indexed file. Close the stream before closing this reader. */
    public Optional<InputStream> openFile(String relativePath) throws IOException {
        if (!files.contains(relativePath)) {
            return Optional.empty();
        }
        return Optional.of(jar.getInputStream(jar.getJarEntry(PREFIX + relativePath)));
    }

    /** Copies the indexed files, including the original index, preserving paths and bytes. */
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
