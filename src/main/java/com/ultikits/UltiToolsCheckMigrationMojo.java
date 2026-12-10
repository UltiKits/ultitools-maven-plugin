package com.ultikits;

import com.ultikits.docs.BundleReader;
import com.ultikits.migration.MigrationTable;
import com.ultikits.migration.SourceScanner;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Checks Java sources against the resolved framework's migration table. */
@Mojo(name = "check-migration", defaultPhase = LifecyclePhase.PROCESS_SOURCES,
        requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
public class UltiToolsCheckMigrationMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    private File buildDirectory;

    @Parameter(defaultValue = "${project.build.sourceEncoding}", readonly = true)
    private String sourceEncoding;

    @Parameter(property = "ultitools.migration.skip", defaultValue = "false")
    private boolean skip;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("UltiTools migration check skipped");
            logSummary(0, 0);
            return;
        }
        List<MigrationTable.Entry> entries = loadMigrations();
        if (entries.isEmpty()) {
            logSummary(0, 0);
            return;
        }
        Charset encoding;
        try {
            encoding = sourceEncoding == null || sourceEncoding.isEmpty()
                    ? Charset.defaultCharset() : Charset.forName(sourceEncoding);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException("Invalid project.build.sourceEncoding: " + sourceEncoding, e);
        }
        CharsetDecoder decoder = encoding.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        Path projectRoot = project.getBasedir().toPath().toAbsolutePath().normalize();
        Path docs = buildDirectory.toPath().toAbsolutePath().normalize().resolve("ultitools-docs");
        SourceScanner scanner = new SourceScanner(entries);
        Set<String> roots = new LinkedHashSet<>(project.getCompileSourceRoots());
        roots.addAll(project.getTestCompileSourceRoots());
        ScanResult result = new ScanResult();
        for (String sourceRoot : roots) {
            Path root = projectRoot.resolve(sourceRoot).normalize();
            scanSources(projectRoot, root, docs, decoder, scanner, result);
        }
        logSummary(result.files.size(), entries.size());
        if (result.removed > 0) {
            throw new MojoFailureException("UltiTools migration check found " + result.removed
                    + " reference(s) to removed APIs; see the errors above");
        }
    }

    private void logSummary(int files, int rows) {
        getLog().info("Checked " + files + " Java file(s) against " + rows + " class/annotation migration row(s)");
    }

    private List<MigrationTable.Entry> loadMigrations() {
        Artifact framework = ResolvedArtifacts.jar(project, "UltiTools-API");
        if (framework == null) {
            getLog().info("No resolved com.ultikits:UltiTools-API JAR; skipping UltiTools migration check");
            return Collections.emptyList();
        }
        String coordinate = framework.getArtifactId() + ":" + framework.getBaseVersion();
        try {
            Optional<BundleReader> bundle = BundleReader.open(framework.getFile().toPath());
            if (bundle.isPresent()) {
                try (BundleReader reader = bundle.get()) {
                    Optional<InputStream> table = reader.openFile(MigrationTable.BUNDLE_PATH);
                    if (table.isPresent()) {
                        try (InputStream input = table.get()) {
                            return MigrationTable.read(input);
                        }
                    }
                }
            }
            getLog().info("No embedded UltiTools migration table in " + coordinate + "; skipping migration check");
        } catch (IOException e) {
            getLog().warn("Skipping UltiTools migration check for " + coordinate + ": " + e.getMessage());
        }
        return Collections.emptyList();
    }

    private void scanSources(Path projectRoot, Path root, Path docs, CharsetDecoder decoder,
                             SourceScanner scanner, ScanResult result) throws MojoExecutionException {
        if (!Files.isDirectory(root)) {
            return;
        }
        Path current = root;
        try (Stream<Path> paths = Files.walk(root)) {
            Iterator<Path> sources = paths.filter(path -> Files.isRegularFile(path)
                    && path.getFileName().toString().endsWith(".java")).sorted().iterator();
            while (sources.hasNext()) {
                current = sources.next();
                if (!result.files.add(current)) {
                    continue;
                }
                String file = displayPath(projectRoot, current);
                String source = decoder.decode(ByteBuffer.wrap(Files.readAllBytes(current))).toString();
                scanner.scan(source, (line, entry) -> {
                    String message = file + ":" + line + ": " + entry.qualifiedName
                            + (entry.removed ? " was removed" : " was deprecated") + " in " + entry.since
                            + " | How to migrate: " + entry.replacement
                            + " | Read: " + displayPath(projectRoot, docs) + "/" + entry.anchor;
                    if (entry.removed) {
                        result.removed++;
                        getLog().error(message);
                    } else {
                        getLog().warn(message);
                    }
                });
            }
        } catch (IOException | UncheckedIOException e) {
            throw new MojoExecutionException("Could not scan Java sources at " + displayPath(projectRoot, current), e);
        }
    }

    private static final class ScanResult {
        private final Set<Path> files = new HashSet<>();
        private int removed;
    }

    private static String displayPath(Path projectRoot, Path path) {
        Path relative = path.startsWith(projectRoot) ? projectRoot.relativize(path) : path;
        return relative.toString().replace(File.separatorChar, '/');
    }
}
