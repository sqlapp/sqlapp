/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussTypeReader;
import dev.sqlapp.data.db.dialect.test.NamedTypeColumnAssertions;
import dev.sqlapp.data.db.metadata.TypeColumnReader;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussNamedTypeColumnTest {
	private static final class AttributeReaderFactory extends OpenGaussTypeReader {
		private AttributeReaderFactory(final Dialect dialect) {
			super(dialect);
		}

		private TypeColumnReader create() {
			return newColumnFactory();
		}
	}

	private final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();

	@BeforeAll
	void startContainer() throws Exception {
		opengauss.start();
	}

	@AfterAll
	void stopContainer() {
		opengauss.stop();
	}

	@Test
	void readsColumnsOfNamedTypes() throws Exception {
		try (var connection = opengauss.connect(OpenGaussTestDatabase.PG_DATABASE, "")) {
			NamedTypeColumnAssertions.verify(connection, '"', true, null);
		}
	}

	@Test
	void readsColumnsOfNamedTypesWithDolphin() throws Exception {
		try (var connection = opengauss.connect(OpenGaussTestDatabase.B_DATABASE, "")) {
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'")) {
				rows.next();
				Assumptions.assumeTrue(rows.getInt(1) > 0, "the server has no dolphin extension");
			}
			// dolphin rejects the query for the composite types themselves
			// ("attribute number 7 does not exists"), so read their attributes alone.
			NamedTypeColumnAssertions.verify(connection, '`', false,
					dialect -> new AttributeReaderFactory(dialect).create());
		}
	}
}
