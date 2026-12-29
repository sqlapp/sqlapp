/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import java.util.List;

import dev.sqlapp.jdbc.client.EntityGenerationResult;

/**
 * A successful publication or dry run. Paths are relative to outputDirectory,
 * using '/'. Failures throw and do not set the command's result.
 *
 * @param generation successful in-memory generation, including diagnostics
 * @param actions proposed source operations, also retained after publication
 * @param dryRun true when no filesystem changes were made
 * @param completedPaths completed publication steps; empty in a dry run
 * @param pendingPaths remaining publication steps; empty after publication
 */
public record GenerateJavaEntitiesResult(EntityGenerationResult generation, List<FileAction> actions,
		boolean dryRun, List<String> completedPaths, List<String> pendingPaths) {

	public GenerateJavaEntitiesResult {
		actions = List.copyOf(actions);
		completedPaths = List.copyOf(completedPaths);
		pendingPaths = List.copyOf(pendingPaths);
	}

	/** Classification of a source file; the manifest is published separately, last. */
	public enum ActionKind {
		CREATE, REPLACE, DELETE, UNCHANGED, RECOVER
	}

	/**
	 * @param relativePath source path beneath outputDirectory
	 * @param kind creation, replacement, deletion, unchanged content or recovery
	 *             of a missing managed file
	 */
	public record FileAction(String relativePath, ActionKind kind) {
	}
}
