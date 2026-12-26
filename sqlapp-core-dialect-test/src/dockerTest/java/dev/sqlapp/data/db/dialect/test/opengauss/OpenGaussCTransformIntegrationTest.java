/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

/** The openGauss Transform suite in a Teradata-compatible ({@code C}) database. */
class OpenGaussCTransformIntegrationTest extends OpenGaussTransformIntegrationTest {
	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.C_DATABASE;
	}
}
