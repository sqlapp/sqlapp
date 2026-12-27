/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.ResultSet;
import java.lang.reflect.Proxy;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;

class SqlServerForeignKeyMetadataTest {
	@Test
	void preservesEnabledTrustAndReplicationStatesInXml() throws Exception {
		var reader = new SqlServer2005ForeignKeyConstraintReader(DialectHolder.defaultDialect2005);
		for (boolean flag : new boolean[] { false, true }) {
			Map<String, Object> values = Map.of("constraint_name", "FK_child_parent", "schema_name", "dbo",
					"table_name", "child", "catalog_name", "catalog", "is_disabled", flag ? 1 : 0, "is_not_trusted",
					flag, "is_not_for_replication", flag, "update_referential_action_desc", "NO_ACTION",
					"delete_referential_action_desc", "CASCADE");
			Object[] last = { null };
			ResultSet row = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { ResultSet.class }, (proxy, method, args) -> {
						if (method.getName().equals("wasNull")) return last[0] == null;
						Object value = args != null && args.length > 0 ? values.get(args[0]) : null;
						last[0] = value;
						return switch (method.getName()) {
						case "getString", "getNString" -> value == null ? null : value.toString();
						case "getObject" -> value;
						case "getBoolean" -> Boolean.TRUE.equals(value);
						case "getInt" -> value == null ? 0 : ((Number) value).intValue();
						default -> null;
						};
					});
			ForeignKeyConstraint constraint = reader.createForeignKeyConstraint(new ExResultSet(row) {
				@Override
				public boolean contains(String label) {
					return values.containsKey(label);
				}
			});
			assertEquals(!flag, !Boolean.FALSE.equals(constraint.getEnforced()));
			assertEquals(!flag, constraint.getValidated());
			assertEquals(Boolean.toString(flag), constraint.getSpecifics().get("is_not_for_replication"));
			var table = new dev.sqlapp.data.schemas.Table("child");
			table.getConstraints().add(constraint);
			dev.sqlapp.data.schemas.Table restored = SchemaUtils.readXml(new java.io.StringReader(table.asXml()));
			assertEquals(constraint.getSpecifics(), restored.getConstraints().get(0).getSpecifics());
			assertEquals(!Boolean.FALSE.equals(constraint.getEnforced()), restored.getConstraints().get(0).getEnforced());
		}
	}

	@Test
	void ordersCompositeKeysByConstraintOrdinal() throws Exception {
		try (var stream = getClass().getResourceAsStream("foreignKeyConstraints2005.sql")) {
			assertNotNull(stream);
			String sql = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			assertTrue(sql.contains("fk.name, fkc.constraint_column_id"));
			assertFalse(sql.contains("fk.name, fkc.parent_column_id"));
		}
	}
}
