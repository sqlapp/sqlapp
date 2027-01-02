/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import dev.sqlapp.data.schemas.NullsDistinct;

/** Reads {@code NULLS_DISTINCT} of the H2 2.2+ information schema. */
final class H2NullTreatment {
	private H2NullTreatment() {
	}

	static NullsDistinct parse(String value) {
		if (value == null) {
			return null;
		}
		return switch (value) {
		case "YES" -> NullsDistinct.Distinct;
		case "NO" -> NullsDistinct.NotDistinct;
		case "ALL" -> NullsDistinct.AllDistinct;
		default -> throw new IllegalArgumentException("Unknown H2 NULLS_DISTINCT value: " + value);
		};
	}
}
