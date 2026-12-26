/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.sql.SequenceGenerator;

class TiDbSequenceAllocationTest {
	@Test
	void batchesActualValuesAcrossConnectionsAndSupportsDescendingSequences() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_sequence_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement();
				var other = TiDbTestServer.connect(database, null)) {
			statement.execute("CREATE SEQUENCE `odd sequence` START WITH 11 INCREMENT BY 3 NOCACHE NOCYCLE");
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var count = new AtomicInteger();
			var counted = CountingJdbc.wrap(connection, sql -> sql.startsWith("WITH RECURSIVE"), count);
			var sequence = new Sequence("odd sequence").setSchemaName(database).setIncrementBy(BigInteger.valueOf(3));
			try (var first = new SequenceGenerator(counted, dialect, sequence);
					var second = new SequenceGenerator(other, dialect, sequence)) {
				assertTrue(first.get(0).isEmpty());
				assertEquals(0, count.get());
				var values = first.get(1003);
				assertEquals(1003, values.size());
				assertEquals(2, count.get());
				assertEquals(1003, new HashSet<>(values).size());
				assertEquals(11L, ((Number) values.getFirst()).longValue());
				assertEquals(3017L, ((Number) values.getLast()).longValue());
				assertEquals(3020L, ((Number) second.get(1).getFirst()).longValue());
			}
			statement.execute("CREATE SEQUENCE backwards START WITH 100 INCREMENT BY -2 MINVALUE -100 MAXVALUE 100 NOCACHE NOCYCLE");
			try (var generator = new SequenceGenerator(connection, dialect, new Sequence("backwards").setSchemaName(database))) {
				assertEquals(java.util.List.of(100L, 98L, 96L), generator.get(3).stream().map(v -> ((Number) v).longValue()).toList());
			}
			statement.execute("CREATE SEQUENCE cycling START WITH 1 MINVALUE 1 MAXVALUE 3 NOCACHE CYCLE");
			try (var generator = new SequenceGenerator(connection, dialect, new Sequence("cycling").setSchemaName(database))) {
				assertEquals(java.util.List.of(1L, 2L, 3L, 1L, 2L), generator.get(5).stream().map(v -> ((Number) v).longValue()).toList());
			}
			statement.execute("CREATE SEQUENCE exhausted START WITH 1 MAXVALUE 3 NOCACHE NOCYCLE");
			try (var generator = new SequenceGenerator(connection, dialect, new Sequence("exhausted").setSchemaName(database))) {
				assertThrows(java.sql.SQLException.class, () -> generator.get(4));
			}
			statement.execute("CREATE SEQUENCE cached START WITH 1 INCREMENT BY 3 CACHE 10 NOCYCLE");
			var cached = new Sequence("cached").setSchemaName(database);
			try (var first = new SequenceGenerator(connection, dialect, cached);
					var second = new SequenceGenerator(other, dialect, cached);
					var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
				var a = executor.submit(() -> first.get(97));
				var b = executor.submit(() -> second.get(97));
				var values = new java.util.ArrayList<Object>(a.get(30, java.util.concurrent.TimeUnit.SECONDS));
				values.addAll(b.get(30, java.util.concurrent.TimeUnit.SECONDS));
				assertEquals(194, values.size());
				assertEquals(194, new HashSet<>(values).size());
				assertTrue(values.stream().allMatch(v -> (((Number) v).longValue() - 1) % 3 == 0));
			}
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}
}
