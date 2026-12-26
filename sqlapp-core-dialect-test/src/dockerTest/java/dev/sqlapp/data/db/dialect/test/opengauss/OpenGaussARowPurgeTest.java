/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

/** {@link OpenGaussRowPurgeTest} in an Oracle-compatible ({@code A}) database. */
class OpenGaussARowPurgeTest extends OpenGaussRowPurgeTest {

	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.A_DATABASE;
	}
}
