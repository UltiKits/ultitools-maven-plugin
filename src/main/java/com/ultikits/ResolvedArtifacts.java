package com.ultikits;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.project.MavenProject;

final class ResolvedArtifacts {
    private ResolvedArtifacts() {
    }

    static Artifact jar(MavenProject project, String artifactId) {
        for (Artifact artifact : project.getArtifacts()) {
            if ("com.ultikits".equals(artifact.getGroupId()) && artifactId.equals(artifact.getArtifactId())
                    && "jar".equals(artifact.getType()) && !artifact.hasClassifier()
                    && artifact.getFile() != null && artifact.getFile().isFile()) {
                return artifact;
            }
        }
        return null;
    }
}
