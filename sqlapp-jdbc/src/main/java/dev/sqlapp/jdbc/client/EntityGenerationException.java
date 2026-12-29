/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.jdbc.client.EntityGenerationResult.Diagnostic;
import dev.sqlapp.jdbc.client.EntityGenerationResult.Severity;

/**
 * Invalid input or generation plan. No source set may be published after this
 * failure.
 */
public final class EntityGenerationException extends SqlappJdbcException {
	private static final long serialVersionUID = 1L;
	private final transient List<Diagnostic> diagnostics;

	public EntityGenerationException(final List<Diagnostic> diagnostics) {
		super("Invalid entity generation:\n  " + diagnostics.stream().filter(d -> d.severity() == Severity.ERROR)
				.map(Diagnostic::toString).collect(Collectors.joining("\n  ")));
		this.diagnostics = List.copyOf(diagnostics);
	}

	/** All diagnostics, including warnings; empty after deserialization. */
	public List<Diagnostic> getDiagnostics() {
		return diagnostics == null ? List.of() : diagnostics;
	}

	public List<Diagnostic> getErrors() {
		return getDiagnostics().stream().filter(d -> d.severity() == Severity.ERROR).toList();
	}
}
