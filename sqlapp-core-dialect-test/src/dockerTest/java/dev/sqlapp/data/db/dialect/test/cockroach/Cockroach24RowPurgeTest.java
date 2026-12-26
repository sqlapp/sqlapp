/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.cockroach;

/** {@link CockroachRowPurgeTest} on CockroachDB 24.3. */
class Cockroach24RowPurgeTest extends CockroachRowPurgeTest {

	@Override
	protected String image() {
		return "cockroachdb/cockroach:v24.3.39";
	}
}
