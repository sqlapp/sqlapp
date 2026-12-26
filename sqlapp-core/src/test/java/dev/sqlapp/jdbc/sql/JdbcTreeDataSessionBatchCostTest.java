/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** The work per row of a JDBC batch must not depend on the batch size. */
class JdbcTreeDataSessionBatchCostTest {

	/** Observed work of one batch. */
	private static final class Cost {
		final AtomicInteger valueReads = new AtomicInteger();
		int prepares;
		int binds;
		int addBatches;
		int executions;
	}

	@Test
	void valueReadsPerRowDoNotGrowWithTheBatchSize() throws Exception {
		final int small = insert(20).valueReads.get();
		final int large = insert(200).valueReads.get();
		assertTrue(small > 0);
		// Ten times the rows: ten times the reads, not a hundred times.
		assertTrue(large <= small * 11, "20 rows: " + small + " reads, 200 rows: " + large + " reads");
	}

	@Test
	void everyRowIsBoundOnceToOneStatement() throws Exception {
		final Cost cost = insert(50);
		assertEquals(1, cost.prepares);
		assertEquals(50, cost.addBatches);
		assertEquals(1, cost.executions);
		assertEquals(50 * 2, cost.binds);
	}

	private Cost insert(final int rows) throws SQLException {
		final Cost cost = new Cost();
		try (Connection raw = DriverManager.getConnection("jdbc:hsqldb:mem:" + UUID.randomUUID(), "sa", "")) {
			try (var statement = raw.createStatement()) {
				statement.execute("CREATE TABLE T(ID INTEGER PRIMARY KEY, V INTEGER)");
			}
			raw.setAutoCommit(false);
			final Table table = new Table("T");
			table.setDialect(DialectResolver.getInstance().getDialect(raw));
			table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
			table.getColumns().add(new Column("V").setDataType(DataType.INT));
			table.setPrimaryKey(table.getColumns().get("ID"));
			try (var session = new JdbcTreeDataSession(counting(raw, cost), table)) {
				session.setRootBatchSize(rows);
				session.executeInTransaction(active -> {
					for (int i = 1; i <= rows; i++) {
						final int value = i * 10;
						final Supplier<Integer> counted = () -> {
							cost.valueReads.incrementAndGet();
							return value;
						};
						final var row = active.newRow(table);
						row.put("ID", i);
						row.put("V", counted);
						row.insert();
					}
				});
			}
			try (var statement = raw.createStatement();
					var result = statement.executeQuery("SELECT COUNT(*) FROM T WHERE V = ID * 10")) {
				assertTrue(result.next());
				assertEquals(rows, result.getInt(1));
			}
		}
		return cost;
	}

	private static Connection counting(final Connection connection, final Cost cost) {
		return proxy(Connection.class, connection, (name, result) -> {
			if (!name.equals("prepareStatement")) {
				return result;
			}
			cost.prepares++;
			return proxy(PreparedStatement.class, result, (method, value) -> {
				switch (method) {
				case "addBatch" -> cost.addBatches++;
				case "executeBatch" -> cost.executions++;
				case "setInt", "setObject", "setNull" -> cost.binds++;
				default -> {
				}
				}
				return value;
			});
		});
	}

	private interface Interceptor {
		Object after(String method, Object result);
	}

	private static <T> T proxy(final Class<T> type, final Object target, final Interceptor interceptor) {
		return type
				.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> {
					try {
						return interceptor.after(method.getName(), method.invoke(target, args));
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				}));
	}
}
