/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.sybase.DialectHolder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class SybaseColumnDefinitionQueryTest {
	@Test
	void definitionsAreNotQueriedWithoutDefaultsOrComputedColumns() {
		final int[] queries = { 0 };
		final var reader = new SybaseColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				queries[0]++;
				return null;
			}
		};
		assertEquals(List.of(), reader.doGetAll(null, new ParametersContext(), null));
		assertEquals(1, queries[0]);
	}
}
