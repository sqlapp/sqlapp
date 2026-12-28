/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

/** {@link FirebirdRowPurgeTest} on Firebird 4.0. */
class Firebird40RowPurgeTest extends FirebirdRowPurgeTest {

	@Override
	protected String image() {
		return "jacobalberty/firebird:v4.0";
	}
}
