/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

/** {@link OpenGaussRowPurgeTest} in a Teradata-compatible ({@code C}) database. */
class OpenGaussCRowPurgeTest extends OpenGaussRowPurgeTest {

	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.C_DATABASE;
	}
}
