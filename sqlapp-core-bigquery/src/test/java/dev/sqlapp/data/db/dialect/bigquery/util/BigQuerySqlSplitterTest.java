/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;

class BigQuerySqlSplitterTest {

	private static int count(final String script) {
		return DialectResolver.getInstance().getDialect("BigQuery", 1, 0).createSqlSplitter().parse(script).size();
	}

	@ParameterizedTest
	@ValueSource(strings = { "IF TRUE THEN SELECT 1; END IF;", "IF (TRUE) THEN SELECT 1; ELSEIF a THEN SELECT 2; END IF;",
			"WHILE a DO SELECT 1; END WHILE;", "a: LOOP LEAVE a; END LOOP;", "REPEAT SELECT 1; UNTIL TRUE END REPEAT;",
			"FOR r IN (SELECT 1) DO IF a THEN SELECT 1; ELSE SELECT 2; END IF; END FOR;",
			"CASE 1 WHEN 1 THEN SELECT 1; ELSE SELECT IF(TRUE, 1, 2); END CASE;",
			"BEGIN SELECT CASE WHEN a THEN IF(a, 1, 2) ELSE REPEAT('a', 3) END; EXCEPTION WHEN ERROR THEN SELECT 1; END;",
			"BEGIN -- comment\n BEGIN TRANSACTION; SELECT 1; COMMIT TRANSACTION; END;" })
	void keepsControlStatementsWhole(final String statement) {
		assertEquals(2, count(statement + " SELECT 2;"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "BEGIN TRANSACTION; SELECT 1; COMMIT TRANSACTION; SELECT 2;",
			"BEGIN; SELECT 1; COMMIT; SELECT 2;", "begin /* x */ transaction; SELECT 1; COMMIT; SELECT 2;" })
	void transactionStartIsNotABlock(final String script) {
		assertEquals(4, count(script));
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT IF(TRUE, 1, 2); SELECT 2;", "DROP TABLE IF EXISTS t; SELECT 2;",
			"SELECT REPEAT('a', 3); SELECT 2;", "MERGE t USING s ON a WHEN MATCHED THEN UPDATE SET a = 1; SELECT 2;",
			"SELECT CASE a WHEN 1 THEN CASE b WHEN 2 THEN 3 END END; SELECT 2;" })
	void functionsAndOptionalClausesAreNotBlocks(final String script) {
		assertEquals(2, count(script));
	}
}
