/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * The native UPSERT of each product when columns are for new rows only. Nothing
 * is sent to a database.
 */
class FileImportSqlTest {

	@ParameterizedTest
	@CsvSource({ "H2, 2, 3", "HSQL Database Engine, 2, 7", "Oracle, 19, 0", "PostgreSQL, 9, 5", "PostgreSQL, 16, 0",
			"Microsoft SQL Server, 16, 0" })
	void sparseKeyOnlyMergeAndInsertUseOnlyPresentColumns(final String product, final int major, final int minor) {
		final Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		final var binding = EntityBinding.compile(EntityMapping.of(Employee.class), List.of(WriteFixture.employee()));
		final var merge = new ImportColumns(binding, new FileImport(null, Path.of("x.jsonl")).matchKey("code"),
				ImportOperation.MERGE);
		assertEquals(List.of(), merge.objectHeader(new ImportReader.Line(1, List.of("code")), "x.jsonl", dialect));
		final String sql = ImportBatch.node(dialect, merge, ImportOperation.MERGE).eval(merge.projection().newRow())
				.getSql().toUpperCase(Locale.ROOT);
		assertFalse(sql.contains("WHEN MATCHED"), sql);
		if (product.equals("PostgreSQL") && major == 9)
			assertTrue(sql.contains("NOTHING"), sql);
		final var insert = new ImportColumns(binding, new FileImport(null, Path.of("x.jsonl")), ImportOperation.INSERT);
		assertEquals(List.of(), insert.objectHeader(new ImportReader.Line(1, List.of("code")), "x.jsonl", dialect));
		final String inserted = ImportBatch.node(dialect, insert, ImportOperation.INSERT)
				.eval(insert.projection().newRow()).getSql().toUpperCase(Locale.ROOT);
		assertFalse(inserted.matches("(?s).*\\b(NAME|NOTE|DEPT_ID)\\b.*"), inserted);
	}

	@ParameterizedTest
	@CsvSource({ "H2, 2, 3, WHEN MATCHED", "Oracle, 19, 0, WHEN MATCHED", "PostgreSQL, 16, 0, WHEN MATCHED",
			"PostgreSQL, 18, 0, WHEN MATCHED", "Microsoft SQL Server, 16, 0, WHEN MATCHED",
			"MySQL, 8, 0, ON DUPLICATE KEY UPDATE" })
	void columnsForNewRowsAreNotUpdated(final String product, final int major, final int minor, final String update) {
		final Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		final String sql = sql(dialect, "name", "code", "id", "name", "note");
		final int start = sql.indexOf(update.toUpperCase(Locale.ROOT));
		assertTrue(start > 0, sql);
		final int end = sql.indexOf("WHEN NOT MATCHED");
		final String updated = sql.substring(start, end < start ? sql.length() : end);
		assertTrue(updated.contains("NAME"), sql);
		assertFalse(updated.matches("(?s).*\\b(ID|NOTE|CODE)\\b.*"), sql);
		final String inserted = end < start ? sql.substring(0, start) : sql.substring(end);
		assertTrue(inserted.matches("(?s).*\\bID\\b.*\\bNOTE\\b.*"), sql);
	}

	@ParameterizedTest
	@CsvSource({ "H2, 2, 3", "Oracle, 19, 0", "PostgreSQL, 16, 0", "PostgreSQL, 18, 0", "Microsoft SQL Server, 16, 0" })
	void nothingToUpdateLeavesOutTheUpdate(final String product, final int major, final int minor) {
		final Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		final String sql = sql(dialect, null, "id", "code");
		assertEquals(-1, sql.replace("WHEN NOT MATCHED", "").indexOf("WHEN MATCHED"), sql);
	}

	private static String sql(final Dialect dialect, final String updated, final String... headers) {
		final FileImport settings = new FileImport(null, Path.of("x.csv")).into(Employee.class).matchKey("code")
				.keepIdentity();
		if (updated != null) {
			settings.updateColumns(updated);
		}
		final EntityBinding binding = EntityBinding.compile(EntityMapping.of(Employee.class),
				List.of(WriteFixture.employee()));
		final ImportColumns columns = new ImportColumns(binding, settings, ImportOperation.MERGE);
		assertEquals(List.of(), columns.header(new ImportReader.Line(1, List.of((Object[]) headers)), "x.csv", false));
		return ImportBatch.node(dialect, columns, ImportOperation.MERGE).eval(columns.projection().newRow()).getSql()
				.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
	}
}
