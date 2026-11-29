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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Checks Java sources against the resolved framework's migration table. */
@Mojo(name = "check-migration", defaultPhase = LifecyclePhase.PROCESS_SOURCES,
        requiresDependencyResolution = ResolutionScope.TEST)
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
            return;
        }
        List<MigrationTable.Entry> entries = loadMigrations();
        if (entries.isEmpty()) {
            return;
        }
        Charset encoding;
        try {
            encoding = sourceEncoding == null || sourceEncoding.isEmpty()
                    ? StandardCharsets.UTF_8 : Charset.forName(sourceEncoding);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException("Invalid project.build.sourceEncoding: " + sourceEncoding, e);
        }
        Path projectRoot = project.getBasedir().toPath().toAbsolutePath().normalize();
        Path docs = buildDirectory.toPath().toAbsolutePath().normalize().resolve("ultitools-docs");
        SourceScanner scanner = new SourceScanner(entries);
        int removed = scanSources(projectRoot, "src/main/java", docs, encoding, scanner)
                + scanSources(projectRoot, "src/test/java", docs, encoding, scanner);
        if (removed > 0) {
            throw new MojoFailureException("UltiTools migration check found " + removed
                    + " reference(s) to removed APIs; see the errors above");
        }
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

    private int scanSources(Path projectRoot, String sourceRoot, Path docs, Charset encoding, SourceScanner scanner)
            throws MojoExecutionException {
        Path root = projectRoot.resolve(sourceRoot);
        if (!Files.exists(root)) {
            return 0;
        }
        int[] removed = {0};
        Path current = root;
        try (Stream<Path> paths = Files.walk(root)) {
            Iterator<Path> sources = paths.filter(path -> Files.isRegularFile(path)
                    && path.getFileName().toString().endsWith(".java")).sorted().iterator();
            while (sources.hasNext()) {
                current = sources.next();
                String file = displayPath(projectRoot, current);
                String source = encoding.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(current))).toString();
                scanner.scan(source, (line, entry) -> {
                    String message = file + ":" + line + ": " + entry.qualifiedName
                            + (entry.removed ? " was removed" : " was deprecated") + " in " + entry.since
                            + " | How to migrate: " + entry.replacement
                            + " | Read: " + displayPath(projectRoot, docs) + "/" + entry.anchor;
                    if (entry.removed) {
                        removed[0]++;
                        getLog().error(message);
                    } else {
                        getLog().warn(message);
                    }
                });
            }
        } catch (IOException | UncheckedIOException e) {
            throw new MojoExecutionException("Could not scan Java sources at " + displayPath(projectRoot, current), e);
        }
        return removed[0];
    }

    private static String displayPath(Path projectRoot, Path path) {
        Path relative = path.startsWith(projectRoot) ? projectRoot.relativize(path) : path;
        return relative.toString().replace(File.separatorChar, '/');
    }
}
