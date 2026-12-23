/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.partition.ParentTableIdentity;
import dev.sqlapp.data.db.partition.PartitionPlanIssue;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

/**
 * Rows whose partition key is {@code NULL}: MySQL keeps them in the lowest
 * partition, which is detached when it expires, but they are not expired.
 */
class MySqlPartitionNullKeyTest {

	private static final ParentTableIdentity PARENT = new ParentTableIdentity(1, "shop", "orders");

	@Test
	void refusesToDetachTheLowestPartitionWithNullKeys() {
		FakeConnection fake = new FakeConnection("`created`", "date", "YES", 1);
		SQLException e = assertThrows(SQLException.class,
				() -> new MySqlPartitionApplySupport().requireNoNullKeyRows(fake.connection(), PARENT, "p2024"));
		assertTrue(e.getMessage().contains("the column created is NULL"), e.getMessage());
		assertTrue(fake.queries.stream().anyMatch(q -> q.contains("PARTITION (`p2024`) WHERE `created` IS NULL")),
				fake.queries::toString);
	}

	@Test
	void detachesTheLowestPartitionWithoutNullKeys() {
		FakeConnection fake = new FakeConnection("`created`", "date", "YES", 0);
		assertDoesNotThrow(
				() -> new MySqlPartitionApplySupport().requireNoNullKeyRows(fake.connection(), PARENT, "p2024"));
	}

	@Test
	void readsNoRowsForANotNullColumnKeyOrAnotherPartition() throws SQLException {
		FakeConnection notNull = new FakeConnection("`created`", "date", "NO", 1);
		new MySqlPartitionApplySupport().requireNoNullKeyRows(notNull.connection(), PARENT, "p2024");
		assertFalse(notNull.queries.stream().anyMatch(q -> q.contains("IS NULL")), notNull.queries::toString);

		FakeConnection other = new FakeConnection("to_days(`created`)", "date", "YES", 1);
		new MySqlPartitionApplySupport().requireNoNullKeyRows(other.connection(), PARENT, "p2025");
		assertEquals(1, other.queries.size(), other.queries::toString);
	}

	/** A zero date in a NOT NULL column gives a NULL date function key. */
	@Test
	void readsTheKeyOfADateFunctionEvenForANotNullColumn() {
		FakeConnection fake = new FakeConnection("to_days(`created`)", "date", "NO", 1);
		SQLException e = assertThrows(SQLException.class,
				() -> new MySqlPartitionApplySupport().requireNoNullKeyRows(fake.connection(), PARENT, "p2024"));
		assertTrue(e.getMessage().contains("zero or invalid date"), e.getMessage());
		assertTrue(fake.queries.stream().anyMatch(q -> q.contains("WHERE (TO_DAYS(`created`)) IS NULL")),
				fake.queries::toString);
		assertFalse(fake.queries.stream().anyMatch(q -> q.contains("IS_NULLABLE")), fake.queries::toString);
	}

	@Test
	void nullKeyConditionCoversEveryDateFunction() {
		assertEquals("(YEAR(`created`)) IS NULL",
				MySqlPartitionApplySupport.nullKeyCondition(key("date", "year(`created`)")));
		assertEquals("(EXTRACT(YEAR_MONTH FROM `created`)) IS NULL",
				MySqlPartitionApplySupport.nullKeyCondition(key("datetime", "extract(year_month from `created`)")));
		assertEquals("(TO_SECONDS(`created`)) IS NULL",
				MySqlPartitionApplySupport.nullKeyCondition(key("datetime", "to_seconds(`created`)")));
		// UNIX_TIMESTAMP of a zero TIMESTAMP is 0, a real key, and a column key is NULL
		// only when the column is
		assertEquals(null, MySqlPartitionApplySupport.nullKeyCondition(key("timestamp", "unix_timestamp(`created`)")));
		assertEquals(null, MySqlPartitionApplySupport.nullKeyCondition(key("date", "created")));
	}

	private static MySqlPartitionKeys.Key key(String type, String expression) {
		PartitioningType kind = expression.contains("(") ? PartitioningType.Range : PartitioningType.RangeColumns;
		return MySqlPartitionKeys.recognize(MySqlPartitionKeysTest.table(kind, type, expression));
	}

	@Test
	void planWarnsWhenTheKeyColumnAllowsNull() {
		Table nullable = MySqlPartitionKeysTest.table(PartitioningType.Range, "date", "to_days(`created`)");
		List<PartitionPlanIssue> issues = new MySqlPartitionInspector().validateExpiry(nullable, List.of(nullable));
		assertEquals(1, issues.size(), issues::toString);
		assertEquals(PartitionPlanIssue.Code.NULL_KEY_IN_LOWEST_PARTITION, issues.getFirst().code());
		assertEquals(PartitionPlanIssue.Severity.WARNING, issues.getFirst().severity());

		Table notNull = MySqlPartitionKeysTest.table(PartitioningType.Range, "date", "to_days(`created`)");
		notNull.getColumns().get("created").setNotNull(true);
		assertTrue(new MySqlPartitionInspector().validateExpiry(notNull, List.of(notNull)).isEmpty());
	}

	/**
	 * Answers the queries of the check: two partitions, {@code p2024} the lowest,
	 * keyed by the expression on {@code created}.
	 */
	private static final class FakeConnection {
		final List<String> queries = new ArrayList<>();
		private final Map<String, List<Object[]>> answers = new LinkedHashMap<>();

		FakeConnection(String expression, String type, String nullable, long nullRows) {
			answers.put("SELECT PARTITION_NAME FROM", List.of(new Object[] { "p2024" }, new Object[] { "p2025" }));
			answers.put("SELECT PARTITION_METHOD", List.<Object[]>of(
					new Object[] { expression.startsWith("`") ? "RANGE COLUMNS" : "RANGE", expression, null }));
			answers.put("SELECT COLUMN_NAME, DATA_TYPE", List.<Object[]>of(new Object[] { "created", type }));
			answers.put("SELECT IS_NULLABLE", List.<Object[]>of(new Object[] { nullable }));
			answers.put("null_keys", List.<Object[]>of(new Object[] { nullRows }));
		}

		Connection connection() {
			return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(p, m, a) -> switch (m.getName()) {
					case "prepareStatement" -> statement(PreparedStatement.class, (String) a[0]);
					case "createStatement" -> statement(Statement.class, null);
					default -> throw new UnsupportedOperationException(m.getName());
					});
		}

		private Object statement(Class<?> type, String prepared) {
			return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { type },
					(p, m, a) -> switch (m.getName()) {
					case "setString", "close" -> null;
					case "executeQuery" -> resultSet(prepared != null ? prepared : (String) a[0]);
					default -> throw new UnsupportedOperationException(m.getName());
					});
		}

		private ResultSet resultSet(String sql) {
			queries.add(sql);
			List<Object[]> rows = answers.entrySet().stream().filter(e -> sql.contains(e.getKey())).findFirst()
					.map(Map.Entry::getValue).orElseThrow(() -> new UnsupportedOperationException(sql));
			int[] row = { -1 };
			return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ResultSet.class },
					(p, m, a) -> switch (m.getName()) {
					case "next" -> ++row[0] < rows.size();
					case "getString" -> {
						Object value = rows.get(row[0])[(Integer) a[0] - 1];
						yield value == null ? null : value.toString();
					}
					case "getLong" -> ((Number) rows.get(row[0])[(Integer) a[0] - 1]).longValue();
					case "close" -> null;
					default -> throw new UnsupportedOperationException(m.getName());
					});
		}
	}
}
