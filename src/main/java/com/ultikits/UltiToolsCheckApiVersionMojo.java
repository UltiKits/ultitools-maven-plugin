package com.ultikits;

import com.ultikits.apiversion.ApiLevel;
import com.ultikits.apiversion.ApiVersionCheck;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.VersionRangeRequest;
import org.eclipse.aether.resolution.VersionRangeResolutionException;
import org.eclipse.aether.version.Version;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks that the declared {@code api-version} is high enough for the UltiTools-API members the project uses. */
@Mojo(name = "check-api-version", defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        requiresDependencyResolution = ResolutionScope.COMPILE, threadSafe = true)
public class UltiToolsCheckApiVersionMojo extends AbstractMojo {
    private static final String FRAMEWORK = "com.ultikits:UltiTools-API:";
    private static final Pattern DECLARATION = Pattern.compile(
            "^api-version[ \\t]*:[ \\t]*(['\"]?)([1-9]\\d{0,8})\\1[ \\t]*(?:#.*)?\\r?$", Pattern.MULTILINE);

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    private File classesDirectory;

    @Component
    private RepositorySystem repositorySystem;

    @Parameter(defaultValue = "${repositorySystemSession}", readonly = true, required = true)
    private RepositorySystemSession repositorySession;

    @Parameter(defaultValue = "${project.remoteProjectRepositories}", readonly = true, required = true)
    private List<RemoteRepository> repositories;

    /** Level to check instead of the one in plugin.yml, for projects that are not UltiTools modules. */
    @Parameter(property = "ultitools.apiVersion")
    private Integer apiVersion;

    /** Members the project uses only after checking the framework version: {@code Type} or {@code Type#member}. */
    @Parameter(property = "ultitools.apiVersion.ignoredMembers")
    private List<String> ignoredMembers = new ArrayList<>();

    @Parameter(property = "ultitools.apiVersion.skip", defaultValue = "false")
    private boolean skip;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("UltiTools api-version check skipped");
            return;
        }
        Artifact framework = ResolvedArtifacts.jar(project, "UltiTools-API");
        if (framework == null) {
            getLog().info("No resolved com.ultikits:UltiTools-API JAR; skipping UltiTools api-version check");
            return;
        }
        if (!classesDirectory.isDirectory()) {
            getLog().warn("No compiled classes in " + classesDirectory + "; skipping UltiTools api-version check");
            return;
        }
        int compiled = ApiLevel.of(framework.getBaseVersion());
        if (compiled < 0) {
            throw new MojoExecutionException(FRAMEWORK + framework.getBaseVersion() + " has no API level");
        }
        int declared = declaredLevel();
        String version = ApiLevel.version(declared);
        if (version == null) {
            throw new MojoFailureException("api-version: " + declared + " is not the level of any UltiTools version."
                    + " 7.9.0 is 790; from 7.10.0 on a level is major * 10000 + minor * 100 + patch, so 7.10.0 is 71000");
        }
        if (declared >= compiled) {
            getLog().info("api-version: " + declared + " is not lower than the UltiTools-API "
                    + framework.getBaseVersion() + " dependency");
            return;
        }
        try (ApiVersionCheck check = new ApiVersionCheck(classesDirectory.toPath(), framework.getFile(),
                libraries(framework), ignoredMembers)) {
            check(check, declared, version, framework.getBaseVersion());
        } catch (IOException | IllegalArgumentException e) {
            // ASM reports class files newer than it knows with IllegalArgumentException.
            throw new MojoExecutionException("Could not read the classes to check: " + e.getMessage(), e);
        }
    }

    private void check(ApiVersionCheck check, int declared, String version, String compiledVersion)
            throws IOException, MojoExecutionException, MojoFailureException {
        File floor;
        try {
            floor = resolve(version);
        } catch (ArtifactResolutionException e) {
            throw new MojoExecutionException("Could not resolve " + FRAMEWORK + version + ", the version api-version: "
                    + declared + " stands for. Declare the level of a published version, or run Maven online once: "
                    + e.getMessage(), e);
        }
        List<String> missing = check.missingFrom(floor);
        if (missing.isEmpty()) {
            getLog().info("Checked " + check.classCount() + " class(es): UltiTools-API " + version
                    + " has every framework member they use (api-version: " + declared + ")");
            return;
        }
        for (String member : missing) {
            getLog().error("Not in UltiTools-API " + version + ": " + member);
        }
        throw new MojoFailureException("api-version: " + declared + " is too low: UltiTools-API " + version + " lacks "
                + missing.size() + " framework member(s) this project uses; see the errors above. "
                + advice(check, version, compiledVersion));
    }

    /** Checks the versions between the declared and the compiled one, oldest first. */
    private String advice(ApiVersionCheck check, String version, String compiledVersion) throws IOException {
        List<Version> published;
        try {
            published = repositorySystem.resolveVersionRange(repositorySession, new VersionRangeRequest(
                    new DefaultArtifact(FRAMEWORK + "[" + version + "," + compiledVersion + ")"), repositories, null))
                    .getVersions();
        } catch (VersionRangeResolutionException e) {
            published = new ArrayList<>();
        }
        boolean complete = false;
        String sufficient = compiledVersion;
        for (Version candidate : published) {
            String name = candidate.toString();
            if (name.equals(version)) {
                complete = true;
                continue;
            }
            if (name.endsWith("-SNAPSHOT") || ApiLevel.of(name) < 0) {
                continue;
            }
            try {
                if (check.missingFrom(resolve(name)).isEmpty()) {
                    sufficient = name;
                    break;
                }
            } catch (ArtifactResolutionException e) {
                complete = false;
            }
        }
        String level = "api-version: " + ApiLevel.of(sufficient);
        return complete ? "The lowest version that has them all is " + sufficient + ": declare " + level
                : sufficient + " (" + level + ") has them all; a lower version may too, but not every version could be checked";
    }

    private File resolve(String version) throws ArtifactResolutionException {
        return repositorySystem.resolveArtifact(repositorySession,
                new ArtifactRequest(new DefaultArtifact(FRAMEWORK + version), repositories, null))
                .getArtifact().getFile();
    }

    private List<File> libraries(Artifact framework) {
        List<File> files = new ArrayList<>();
        for (Artifact artifact : project.getArtifacts()) {
            if (artifact != framework && artifact.getFile() != null) {
                files.add(artifact.getFile());
            }
        }
        return files;
    }

    private int declaredLevel() throws MojoExecutionException, MojoFailureException {
        if (apiVersion != null) {
            return apiVersion;
        }
        Path descriptor = classesDirectory.toPath().resolve("plugin.yml");
        String problem = "there is no plugin.yml in " + classesDirectory;
        if (Files.isRegularFile(descriptor)) {
            try {
                Matcher matcher = DECLARATION.matcher(
                        new String(Files.readAllBytes(descriptor), StandardCharsets.UTF_8));
                if (matcher.find()) {
                    return Integer.parseInt(matcher.group(2));
                }
            } catch (IOException e) {
                throw new MojoExecutionException("Could not read " + descriptor, e);
            }
            problem = descriptor + " has no integer api-version";
        }
        throw new MojoFailureException("No UltiTools level to check: " + problem + ". A module declares it there as"
                + " api-version; any other project sets the apiVersion parameter (-Dultitools.apiVersion) to the level"
                + " of the oldest UltiTools version it supports");
    }
}
