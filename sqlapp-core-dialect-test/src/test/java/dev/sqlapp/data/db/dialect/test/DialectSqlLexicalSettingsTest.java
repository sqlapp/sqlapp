/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-dialect-test.
 *
 * sqlapp-core-dialect-test is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-dialect-test is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-dialect-test.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql84;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres17;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle17;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import dev.sqlapp.jdbc.sql.SqlLexicalSettings;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * Verifies {@link Dialect#getSqlLexicalSettings()} across dialect families and
 * derived products on the shared dialect test classpath, and confirms
 * single-source consistency with {@link Dialect#getCountSqlSyntax()}.
 */
class DialectSqlLexicalSettingsTest {

	private static Dialect resolve(final String product, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(product, major, minor, null);
	}

	@Test
	void dialectFamiliesDeclareExpectedLexicalSettings() {
		final SqlLexicalSettings standard = SqlLexicalSettings.standard();
		final SqlLexicalSettings mysqlSettings = SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.dashLineCommentRequiresWhitespace(true)
				.build();
		final SqlLexicalSettings pgSettings = SqlLexicalSettings.builder()
				.dollarQuotedStrings(true)
				.nestedBlockComments(true)
				.build();
		final SqlLexicalSettings oracleSettings = SqlLexicalSettings.builder()
				.alternativeQuoting(true)
				.build();
		final SqlLexicalSettings nestedOnly = SqlLexicalSettings.builder()
				.nestedBlockComments(true)
				.build();
		final SqlLexicalSettings dollarOnly = SqlLexicalSettings.builder()
				.dollarQuotedStrings(true)
				.build();

		assertEquals(standard, DialectResolver.getInstance().getDefaultDialect().getSqlLexicalSettings());

		// Standard SQL families (and MaxDb override)
		assertEquals(standard, resolve("Firebird", 4, 0).getSqlLexicalSettings());
		assertEquals(standard, resolve("Informix Dynamic Server", 14, 10).getSqlLexicalSettings());
		assertEquals(standard, resolve("SAP DB", 7, 9).getSqlLexicalSettings());
		assertEquals(standard, resolve("ACCESS", 4, 0).getSqlLexicalSettings());
		assertEquals(standard, resolve("HDB", 2, 0).getSqlLexicalSettings());

		// Db2, DuckDB, H2, HSQLDB
		assertEquals(nestedOnly, resolve("DB2/LINUXX8664", 11, 5).getSqlLexicalSettings());
		assertEquals(pgSettings, resolve("DuckDB", 1, 2).getSqlLexicalSettings());
		assertEquals(dollarOnly, resolve("H2", 2, 3).getSqlLexicalSettings());
		assertEquals(nestedOnly, resolve("HSQL Database Engine", 2, 7).getSqlLexicalSettings());

		// MySQL family and derived products
		assertEquals(mysqlSettings, resolve("MySQL", 8, 4).getSqlLexicalSettings());
		assertEquals(mysqlSettings, resolve("MariaDB", 11, 4).getSqlLexicalSettings());
		assertEquals(mysqlSettings, new AuroraMySql84().getSqlLexicalSettings());
		assertEquals(mysqlSettings, new OceanBaseMySql43().getSqlLexicalSettings());
		assertEquals(mysqlSettings, new TiDb75().getSqlLexicalSettings());

		// Oracle family
		assertEquals(oracleSettings, resolve("Oracle", 23, 0).getSqlLexicalSettings());

		// PostgreSQL family and derived products (EDB Postgres Advanced Server extends Postgres)
		assertEquals(pgSettings, resolve("PostgreSQL", 17, 0).getSqlLexicalSettings());
		assertEquals(pgSettings, new AlloyDB17().getSqlLexicalSettings());
		assertEquals(pgSettings, new AuroraPostgres17().getSqlLexicalSettings());
		assertEquals(pgSettings, new CockroachDB().getSqlLexicalSettings());
		assertEquals(pgSettings, new EdbOracle17().getSqlLexicalSettings());
		assertEquals(pgSettings, new OpenGauss(7, 0, 0).getSqlLexicalSettings());
		assertEquals(pgSettings, new Yugabyte15().getSqlLexicalSettings());

		// Spanner, SQLite, SQL Server, Sybase, Vertica
		assertEquals(SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.build(), resolve("Google Cloud Spanner", 1, 0).getSqlLexicalSettings());
		assertEquals(SqlLexicalSettings.builder()
				.bracketQuotedIdentifiers(true)
				.backtickQuotedIdentifiers(true)
				.build(), resolve("SQLite", 3, 45).getSqlLexicalSettings());
		assertEquals(SqlLexicalSettings.builder()
				.bracketQuotedIdentifiers(true)
				.nestedBlockComments(true)
				.build(), resolve("Microsoft SQL Server", 16, 0).getSqlLexicalSettings());
		assertEquals(SqlLexicalSettings.builder()
				.bracketQuotedIdentifiers(true)
				.nestedBlockComments(true)
				.build(), resolve("Adaptive Server Enterprise", 16, 0).getSqlLexicalSettings());
		assertEquals(dollarOnly, resolve("Vertica Database", 25, 1).getSqlLexicalSettings());
	}

	@Test
	void countSqlSyntaxMatchesDialectLexicalSettingsEverywhere() {
		final List<Dialect> all = List.of(
				new AlloyDB17(), new AuroraMySql84(), new AuroraPostgres17(),
				new CockroachDB(), resolve("DB2/LINUXX8664", 11, 5), resolve("DuckDB", 1, 2),
				new EdbOracle17(), resolve("Firebird", 4, 0), resolve("H2", 2, 3),
				resolve("HSQL Database Engine", 2, 7), resolve("Informix Dynamic Server", 14, 10),
				resolve("MariaDB", 11, 4), resolve("SAP DB", 7, 9), resolve("ACCESS", 4, 0),
				resolve("MySQL", 8, 4), new OceanBaseMySql43(), new OpenGauss(7, 0, 0),
				resolve("Oracle", 23, 0), resolve("PostgreSQL", 17, 0), resolve("HDB", 2, 0),
				resolve("Google Cloud Spanner", 1, 0), resolve("SQLite", 3, 45),
				resolve("Microsoft SQL Server", 16, 0), resolve("Adaptive Server Enterprise", 16, 0),
				new TiDb75(), resolve("Vertica Database", 25, 1), new Yugabyte15());

		for (final Dialect dialect : all) {
			final SqlLexicalSettings lexical = dialect.getSqlLexicalSettings();
			assertNotNull(lexical, dialect.getClass().getSimpleName());
			final CountSqlSyntax countSyntax = dialect.getCountSqlSyntax();
			if (countSyntax != null) {
				assertEquals(lexical, countSyntax.toLexicalSettings(),
						"CountSqlSyntax lexical settings mismatch for " + dialect.getClass().getSimpleName());
			}
		}
	}
}
