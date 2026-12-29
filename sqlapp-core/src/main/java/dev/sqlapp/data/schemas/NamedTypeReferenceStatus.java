/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

/**
 * Resolution status of a named-type reference on a column or type attribute.
 */
public enum NamedTypeReferenceStatus {
	NOT_APPLICABLE, RESOLVED, UNRESOLVED, AMBIGUOUS, INVALID
}
