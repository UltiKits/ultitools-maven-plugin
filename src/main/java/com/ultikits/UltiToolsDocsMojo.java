package com.ultikits;

import com.ultikits.docs.BundleReader;
import com.ultikits.docs.DocsFiles;
import com.ultikits.docs.GuideCache;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.apache.maven.settings.Settings;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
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
    public void execute() throws MojoExecutionException {
        if (skip) {
            return;
        }
        Artifact framework = resolvedJar("UltiTools-API");
        if (framework == null) {
            getLog().info("No resolved com.ultikits:UltiTools-API JAR; skipping UltiTools docs");
            return;
        }

        // A timestamped SNAPSHOT still uses the base version for both the guide URL and the cache.
        String version = framework.getBaseVersion();
        Path output = buildDirectory.toPath().resolve("ultitools-docs");
        copyBundle(framework, output);
        Artifact testkit = resolvedJar("ultitools-testkit");
        if (testkit != null) {
            copyBundle(testkit, output.resolve("testkit"));
        }
        try {
            Files.copy(new ByteArrayInputStream((version + "\n").getBytes(StandardCharsets.UTF_8)),
                    DocsFiles.destination(output, "VERSION"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new MojoExecutionException("Could not write the UltiTools docs VERSION file", e);
        }

        if (downloadGuide) {
            // Maven's effective local repository also honours -Dmaven.repo.local.
            Path repository = Paths.get(session.getLocalRepository().getBasedir());
            new GuideCache(Clock.systemUTC()).copyGuide(repository, output, version, docsSiteUrl,
                    settings.isOffline() || session.getRequest().isOffline(),
                    session.getRequest().isUpdateSnapshots(), getLog());
        }
    }

    private Artifact resolvedJar(String artifactId) {
        for (Artifact artifact : project.getArtifacts()) {
            if ("com.ultikits".equals(artifact.getGroupId()) && artifactId.equals(artifact.getArtifactId())
                    && "jar".equals(artifact.getType()) && !artifact.hasClassifier()
                    && artifact.getFile() != null && artifact.getFile().isFile()) {
                return artifact;
            }
        }
        return null;
    }

    private void copyBundle(Artifact artifact, Path output) {
        String coordinate = artifact.getArtifactId() + ":" + artifact.getBaseVersion();
        try {
            Optional<BundleReader> bundle = BundleReader.open(artifact.getFile().toPath());
            if (!bundle.isPresent()) {
                getLog().info("No embedded UltiTools documentation bundle in " + coordinate);
                return;
            }
            try (BundleReader reader = bundle.get()) {
                reader.copyTo(output);
            }
        } catch (IOException e) {
            getLog().warn("Could not extract the UltiTools documentation bundle from " + coordinate + ": " + e.getMessage());
        }
    }
}
