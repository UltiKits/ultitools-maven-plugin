package com.ultikits;

import com.ultikits.docs.BundleReader;
import com.ultikits.docs.DocsFiles;
import com.ultikits.docs.GuideCache;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.apache.maven.settings.Settings;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.util.Optional;

/** Copies reference material matching the project's resolved UltiTools dependencies. */
@Mojo(name = "docs", defaultPhase = LifecyclePhase.GENERATE_RESOURCES,
        requiresDependencyResolution = ResolutionScope.TEST)
public class UltiToolsDocsMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    private MavenSession session;

    @Parameter(defaultValue = "${settings}", readonly = true, required = true)
    private Settings settings;

    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    private File buildDirectory;

    @Parameter(property = "ultitools.docs.downloadGuide", defaultValue = "true")
    private boolean downloadGuide;

    @Parameter(property = "ultitools.docs.siteUrl", defaultValue = "https://dev.ultikits.com")
    private String docsSiteUrl;

    @Parameter(property = "ultitools.docs.skip", defaultValue = "false")
    private boolean skip;

    @Override
    public void execute() {
        if (skip) {
            return;
        }
        Artifact framework = ResolvedArtifacts.jar(project, "UltiTools-API");
        Path output = buildDirectory.toPath().resolve("ultitools-docs");
        try {
            if (framework == null) {
                getLog().info("No resolved com.ultikits:UltiTools-API JAR; skipping UltiTools docs generation");
                DocsFiles.refreshOutput(output, null, getLog());
            } else {
                DocsFiles.refreshOutput(output, staged -> writeOutput(framework, staged), getLog());
            }
        } catch (IOException e) {
            getLog().warn("Could not refresh the UltiTools docs output " + output + ": " + e.getMessage());
        }
    }

    private void writeOutput(Artifact framework, Path output) throws IOException {
        // A timestamped SNAPSHOT still uses the base version for both the guide URL and the cache.
        String version = framework.getBaseVersion();
        copyBundle(framework, output);
        Artifact testkit = ResolvedArtifacts.jar(project, "ultitools-testkit");
        if (testkit != null) {
            copyBundle(testkit, output.resolve("testkit"));
        }
        Files.write(DocsFiles.destination(output, "VERSION"), (version + "\n").getBytes(StandardCharsets.UTF_8));

        if (downloadGuide) {
            // Maven's effective local repository also honours -Dmaven.repo.local.
            Path repository = Paths.get(session.getLocalRepository().getBasedir());
            new GuideCache(Clock.systemUTC(), () -> firstOfflineWarning(version))
                    .copyGuide(repository, output, version, docsSiteUrl,
                    settings.isOffline() || session.getRequest().isOffline(),
                    session.getRequest().isUpdateSnapshots(), getLog());
        }
    }

    private boolean firstOfflineWarning(String version) {
        // Maven 3.8.7 can replace a plugin context during parallel initialization.
        // Session clones share the reactor root and the execution request.
        MavenProject root = session.getTopLevelProject();
        String key = "ultitools.docs.offlineWarning." + version;
        synchronized (session.getRequest()) {
            if (root.getContextValue(key) != null) {
                return false;
            }
            root.setContextValue(key, Boolean.TRUE);
            return true;
        }
    }

    private void copyBundle(Artifact artifact, Path output) throws IOException {
        String coordinate = artifact.getArtifactId() + ":" + artifact.getBaseVersion();
        Optional<BundleReader> bundle;
        try {
            bundle = BundleReader.open(artifact.getFile().toPath());
        } catch (IOException e) {
            getLog().warn("Could not extract the UltiTools documentation bundle from " + coordinate + ": " + e.getMessage());
            return;
        }
        if (!bundle.isPresent()) {
            getLog().info("No embedded UltiTools documentation bundle in " + coordinate);
            return;
        }
        try (BundleReader reader = bundle.get()) {
            reader.formatWarning().ifPresent(warning -> getLog().warn(coordinate + ": " + warning));
            reader.versionWarning(artifact.getBaseVersion()).ifPresent(warning -> getLog().warn(coordinate + ": " + warning));
            reader.copyTo(output);
        } catch (IOException e) {
            throw new IOException("Could not extract the UltiTools documentation bundle from " + coordinate
                    + ": " + e.getMessage(), e);
        }
    }
}
