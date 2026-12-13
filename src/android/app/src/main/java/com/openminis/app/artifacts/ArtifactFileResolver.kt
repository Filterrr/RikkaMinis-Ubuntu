package com.openminis.app.artifacts

import java.io.File

/** All stored relPaths are relative to the root named by managedRoot.
 * PROJECT_ROOT paths already start with <projectId>/; never append that id twice.
 * Unknown persisted roots are refused rather than defaulting a write to workspace.
 */
object ArtifactFileResolver {
    fun rootFor(workspace: File, projects: File, managedRoot: String, relPath: String): File? {
        val relative = ArtifactPathPolicy.normalizeRelative(relPath) ?: return null
        val kind = when (managedRoot) {
            ArtifactRootKind.SESSION_WORKSPACE.wire -> ArtifactRootKind.SESSION_WORKSPACE
            ArtifactRootKind.PROJECT_ROOT.wire -> ArtifactRootKind.PROJECT_ROOT
            else -> return null
        }
        if (!ArtifactPathPolicy.matchesRootKind(kind, relative)) return null
        return when (kind) {
            ArtifactRootKind.SESSION_WORKSPACE -> workspace
            ArtifactRootKind.PROJECT_ROOT -> projects
        }
    }

    fun resolve(workspace: File, projects: File, managedRoot: String, relPath: String): File? {
        val root = rootFor(workspace, projects, managedRoot, relPath) ?: return null
        return ArtifactPathPolicy.resolveWithin(root, relPath)
    }
}
