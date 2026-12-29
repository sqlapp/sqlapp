/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.List;
import java.util.Objects;

/**
 * Structured diagnostic for named-type reference inspection and validation.
 */
public record NamedTypeReferenceDiagnostic(Severity severity, Code code, String ownerPath,
		NamedTypeReferenceKind kind, String writtenSchemaName, String effectiveSchemaName, String name, String message,
		List<String> candidates) {

	public enum Severity {
		ERROR, WARNING, INFO
	}

	public enum Code {
		UNRESOLVED,
		AMBIGUOUS_SCHEMA,
		AMBIGUOUS_TARGET,
		CONFLICTING_BINDING,
		INCOMPLETE_DOMAIN_BINDING,
		INVALID_DOMAIN_COMPONENT,
		AMBIGUOUS_DOMAIN_COMPONENT,
		MISSING_EFFECTIVE_SCHEMA,
		CONFLICTING_USAGE_SEMANTICS,
		UNKNOWN_USAGE_SEMANTICS,
		NONCANONICAL_PROPERTIES,
		DEFINITION_AUTHORITY,
		UNMODELED_DEPENDENCY,
		NATIVE_NAME_MISMATCH,
		UNSUPPORTED_RENDERING
	}

	public NamedTypeReferenceDiagnostic {
		Objects.requireNonNull(severity, "severity");
		Objects.requireNonNull(code, "code");
		Objects.requireNonNull(message, "message");
		candidates = candidates == null ? List.of() : List.copyOf(candidates);
	}
}
