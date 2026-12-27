/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import org.junit.jupiter.api.Assumptions;

/**
 * {@link OpenGaussRowPurgeTest} in a MySQL-compatible ({@code B}) database with
 * the {@code dolphin} extension (openGauss 6.0 and 7.0). Skipped on a server
 * without dolphin, which rejects the database.
 */
class OpenGaussBRowPurgeTest extends OpenGaussRowPurgeTest {

	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.B_DATABASE;
	}

	@Override
	protected void assumeUsable() throws Exception {
		try (var connection = dataSource().getConnection(); var statement = connection.createStatement();
				var rows = statement
						.executeQuery("SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'")) {
			rows.next();
			Assumptions.assumeTrue(rows.getLong(1) > 0, "the server has no dolphin extension");
		}
	}
}
