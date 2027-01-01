/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.tidb.TiDb76;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class TiDbCheckConstraintReaderTest {
	private static final String DDL = """
			CREATE TABLE `t` (
			  `id` int DEFAULT NULL,
			  CONSTRAINT `disabled``check` CHECK ((`id` > 0)) /*!80016 NOT ENFORCED */,
			  CONSTRAINT `enabled` CHECK ((`id` < 100))
			) ENGINE=InnoDB
			""";

	private static List<Map<String, String>> checks() {
		return List.of(check("disabled`check", "(`id` > 0)"), check("enabled", "(`id` < 100)"));
	}

	private static Map<String, String> check(String name, String expression) {
		return Map.of("CONSTRAINT_CATALOG", "def", "CONSTRAINT_SCHEMA", "shop", "TABLE_NAME", "t",
				"CONSTRAINT_NAME", name, "CHECK_CLAUSE", expression);
	}

	private static void supply(ResultSetNextHandler handler, List<Map<String, String>> records) {
		for (var record : records) {
			try {
				var rows = new ExResultSet(proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
				case "getString" -> record.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase((String) a[0]))
						.map(Map.Entry::getValue).findFirst().orElse(null);
				default -> throw new AssertionError(m.getName());
				})) {
					@Override
					public boolean contains(String name) { return record.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(name)); }
				};
				rows.setCheckColumns(false);
				handler.handleResultSetNext(rows);
			} catch (SQLException e) { throw new IllegalStateException(e); }
		}
	}

	private static Connection connection(List<String> queries, String ddl) {
		return proxy(Connection.class, (p, m, a) -> {
			if (!m.getName().equals("createStatement")) throw new AssertionError(m.getName());
			return proxy(Statement.class, (s, method, args) -> switch (method.getName()) {
			case "executeQuery" -> {
				queries.add((String) args[0]);
				var first = new boolean[] { true };
				yield proxy(ResultSet.class, (r, rm, ra) -> switch (rm.getName()) {
				case "next" -> { boolean next = first[0]; first[0] = false; yield next; }
				case "getString" -> ddl;
				case "close" -> null;
				default -> throw new AssertionError(rm.getName());
				});
			}
			case "close" -> null;
			default -> throw new AssertionError(method.getName());
			});
		});
	}

	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	@Test
	void readsEnforcementOncePerTableOn76AndGeneratesTheSameState() {
		var queries = new ArrayList<String>();
		var reader = new TiDbCheckConstraintReader(new TiDb76()) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode sql, ParametersContext context, ResultSetNextHandler handler) {
				supply(handler, checks());
				return null;
			}
		};
		var constraints = reader.doGetAll(connection(queries, DDL), new ParametersContext(), null);
		assertEquals(List.of("SHOW CREATE TABLE `shop`.`t`"), queries);
		assertEquals(List.of(false, true), constraints.stream().map(CheckConstraint::getEnforced).toList());
		var table = new dev.sqlapp.data.schemas.Table("t").setSchemaName("shop");
		table.getColumns().add("id", c -> c.setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		table.getConstraints().addAll(constraints);
		String sql = new TiDb76().createSqlFactoryRegistry().createSql(table, dev.sqlapp.data.db.sql.SqlType.CREATE)
				.getFirst().getSqlText();
		assertEquals(1, sql.split("NOT ENFORCED", -1).length - 1, sql);
	}

	@Test
	void reusesThe75TableLookupForEnforcement() {
		var queries = new ArrayList<String>();
		var reader = new TiDb75CheckConstraintReader(new TiDb75()) {
			int catalogs;
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode sql, ParametersContext context, ResultSetNextHandler handler) {
				supply(handler, catalogs++ == 0 ? checks() : List.of(Map.of("TABLE_SCHEMA", "shop", "TABLE_NAME", "t")));
				return null;
			}
		};
		var constraints = reader.doGetAll(connection(queries, DDL), new ParametersContext(), null);
		assertEquals(1, queries.size());
		assertEquals(List.of(false, true), constraints.stream().map(CheckConstraint::getEnforced).toList());
		assertTrue(constraints.stream().allMatch(c -> "t".equals(c.getTableName())));
	}

	@Test
	void doesNotQueryTablesWithoutChecksAndFailsForChangedDefinitions() {
		var reader = new TiDbCheckConstraintReader(new TiDb76()) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode sql, ParametersContext context, ResultSetNextHandler handler) { return null; }
		};
		assertTrue(reader.doGetAll(null, new ParametersContext(), null).isEmpty());
		var changed = new TiDbCheckConstraintReader(new TiDb76()) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode sql, ParametersContext context, ResultSetNextHandler handler) {
				supply(handler, checks()); return null;
			}
		};
		assertThrows(IllegalStateException.class, () -> changed.doGetAll(connection(new ArrayList<>(),
				"CREATE TABLE `t` (`id` int)"), new ParametersContext(), null));
	}

	@Test
	void enforcementTokensInsideTheExpressionAreNotState() {
		var constraint = new CheckConstraint("ck", "(`note` <> 'NOT ENFORCED')");
		assertEquals(true, TiDbCheckConstraintDdl.enforced("""
				CREATE TABLE `t` (
				  CONSTRAINT `ck` CHECK ((`note` <> 'NOT ENFORCED'))
				)
				""", constraint));
		assertNull(TiDbCheckConstraintDdl.enforced(DDL, constraint));
	}
}
