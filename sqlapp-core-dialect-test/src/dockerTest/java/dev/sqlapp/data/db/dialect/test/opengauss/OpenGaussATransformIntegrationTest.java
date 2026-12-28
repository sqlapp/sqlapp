/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;

/**
 * The openGauss Transform suite on an Oracle-compatible ({@code A}) database,
 * where an empty string is NULL and {@code DATE} is {@code TIMESTAMP(0)}.
 */
class OpenGaussATransformIntegrationTest extends OpenGaussTransformIntegrationTest {
	@Override
	protected String databaseName() {
		return OpenGaussTestDatabase.A_DATABASE;
	}

	@Test
	void runsOnAnOracleCompatibleDatabase() throws Exception {
		assertInstanceOf(OpenGaussA.class, DialectResolver.getInstance().getDialect(connection));
	}
}
