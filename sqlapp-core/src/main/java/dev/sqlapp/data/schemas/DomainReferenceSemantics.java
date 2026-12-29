/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

/**
 * Usage semantics of a Domain reference on a column or type attribute.
 */
public enum DomainReferenceSemantics {
	/** The named Domain itself is the declared column or attribute type. */
	TYPE_NAME,
	/** The Domain is associated with an independently declared physical column type. */
	ASSOCIATION
}
