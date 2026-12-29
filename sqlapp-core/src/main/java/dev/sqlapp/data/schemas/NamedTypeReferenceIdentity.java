/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Objects;

/**
 * Authoritative identity of a named Type or Domain reference.
 */
public record NamedTypeReferenceIdentity(NamedTypeReferenceKind kind, String writtenSchemaName,
		String effectiveSchemaName, String name, String componentName) {

	public NamedTypeReferenceIdentity {
		Objects.requireNonNull(kind, "kind");
		if (name == null || name.isEmpty()) {
			throw new IllegalArgumentException("Named type reference requires a nonempty name");
		}
		if (writtenSchemaName != null && writtenSchemaName.isEmpty()) {
			throw new IllegalArgumentException("Named type reference schema cannot be empty");
		}
	}

	public String qualifiedName() {
		final String schema = effectiveSchemaName != null ? effectiveSchemaName : writtenSchemaName;
		final String base = schema == null ? name : schema + "." + name;
		return componentName == null ? base : base + "." + componentName;
	}
}
