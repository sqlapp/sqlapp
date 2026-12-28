/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;

/** The openGauss integration suite in a Teradata-compatible ({@code C}) database. */
class OpenGaussCIntegrationTest extends OpenGaussIntegrationTest {
	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.C_DATABASE;
	}

	@Override
	protected OpenGaussSqlCompatibility compatibility() {
		return OpenGaussSqlCompatibility.C;
	}
}
