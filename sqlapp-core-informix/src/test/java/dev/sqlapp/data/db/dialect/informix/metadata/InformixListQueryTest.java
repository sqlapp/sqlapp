/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class InformixListQueryTest {
	@Test
	void indexIdsAreNotQueriedWithoutIndexes() {
		final List<String> queries = new ArrayList<>();
		final var reader = new InformixIndexReader(DialectHolder.defaultDialect) {
			@Override
			protected void query(Connection c, String resource, ParametersContext p, ResultSetNextHandler h) {
				queries.add(resource);
			}
		};
		assertEquals(List.of(), reader.readIndexes(null, new ParametersContext(), false));
		assertEquals(0, queries.stream().filter(name -> name.matches("index(Routines|OperatorClasses)\\.sql")).count());
	}

	@Test
	void routineParametersAreNotQueriedWithoutUnnamedRoutines() {
		final int[] queries = { 0 };
		final var reader = new InformixRoutinePrivilegeReader(DialectHolder.defaultDialect) {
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
