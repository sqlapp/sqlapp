/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.List;
import java.util.Objects;

/**
 * Result of inspecting a column or type attribute's named-type reference.
 */
public record NamedTypeReferenceResolution(NamedTypeReferenceStatus status, NamedTypeReferenceIdentity identity,
		DomainReferenceSemantics effectiveSemantics, AbstractSchemaObject<?> target, DomainColumn targetComponent,
		List<AbstractSchemaObject<?>> candidates, List<NamedTypeReferenceDiagnostic> diagnostics) {

	public NamedTypeReferenceResolution {
		Objects.requireNonNull(status, "status");
		candidates = candidates == null ? List.of() : List.copyOf(candidates);
		diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
	}

	public static NamedTypeReferenceResolution notApplicable() {
		return new NamedTypeReferenceResolution(NamedTypeReferenceStatus.NOT_APPLICABLE, null, null, null, null,
				List.of(), List.of());
	}

	public boolean hasErrors() {
		return diagnostics.stream().anyMatch(d -> d.severity() == NamedTypeReferenceDiagnostic.Severity.ERROR);
	}

	public boolean isValidBinding() {
		return status != NamedTypeReferenceStatus.NOT_APPLICABLE && status != NamedTypeReferenceStatus.INVALID
				&& identity != null;
	}
}
