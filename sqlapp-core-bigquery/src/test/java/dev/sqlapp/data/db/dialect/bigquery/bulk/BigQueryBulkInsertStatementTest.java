/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;

/** The statement and the JDBC calls of the bulk insert, which BigQuery checks strictly. */
class BigQueryBulkInsertStatementTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("BigQuery", 1, 0);
	private final List<String> calls = new ArrayList<>();
	private String sql;

	@Test
	void insertsRowsWithValuesAndConvertsTextOnTheServer() throws Exception {
		final Table table = new Table("t").setSchemaName("ds");
		table.setDialect(dialect);
		table.getColumns().add(new Column("n").setDataType(DataType.DECIMAL));
		table.getColumns().add(new Column("j").setDataType(DataType.JSON));
		table.getColumns().add(new Column("d").setDataType(DataType.DATETIME));
		final Row first = table.newRow();
		first.put("n", new BigDecimal("1E+30"));
		first.put("j", "{}");
		first.put("d", LocalDateTime.of(2024, 1, 2, 3, 4, 5));
		table.getRows().add(first);
		table.getRows().add(table.newRow());

		assertEquals(2, new BigQueryBulkInsertExecutor(dialect).execute(connection(), table, BulkOption.defaults()));
		final String compact = sql.replaceAll("\\s+", "");
		assertFalse(compact.contains("SELECT"), sql);
		assertTrue(compact.endsWith("VALUES(CAST(?ASBIGNUMERIC),PARSE_JSON(?),?),(CAST(?ASBIGNUMERIC),PARSE_JSON(?),?)"),
				sql);
		assertEquals(List.of("setString[1, 1000000000000000000000000000000]", "setString[2, {}]",
				"setObject[3, 2024-01-02T03:04:05]", "setNull[4, " + Types.VARCHAR + "]",
				"setNull[5, " + Types.VARCHAR + "]", "setNull[6, " + Types.VARCHAR + "]"), calls);
	}

	private Connection connection() {
		final ClassLoader loader = getClass().getClassLoader();
		final Object statement = Proxy.newProxyInstance(loader, new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> {
					if (method.getName().startsWith("set")) {
						calls.add(method.getName() + Arrays.toString(args));
					}
					return method.getReturnType() == int.class ? 2 : null;
				});
		return (Connection) Proxy.newProxyInstance(loader, new Class<?>[] { Connection.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getAutoCommit" -> true;
				case "prepareStatement" -> {
					sql = (String) args[0];
					yield statement;
				}
				default -> null;
				});
	}
}
