/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

/** {@link OpenGaussRowPurgeTest} in a MySQL-compatible ({@code B}) database with the {@code dolphin} extension (openGauss 7.0). */
class OpenGaussBRowPurgeTest extends OpenGaussRowPurgeTest {

	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.B_DATABASE;
	}
}
