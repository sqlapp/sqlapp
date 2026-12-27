/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.sybase.DialectHolder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class SybaseForeignKeyConstraintReaderTest {

	private static Map<String, Object> row(String table, String name, String refCatalog, String refSchema,
			String refTable, int seq, String column, String refColumn) {
		Map<String, Object> row = new HashMap<>();
		row.put("catalog_name", "master");
		row.put("schema_name", "dbo");
		row.put("table_name", table);
		row.put("constraint_name", name);
		row.put("ref_catalog_name", refCatalog);
		row.put("ref_schema_name", refSchema);
		row.put("ref_table_name", refTable);
		row.put("key_seq", seq);
		row.put("column_name", column);
		row.put("ref_column_name", refColumn);
		return row;
	}

	@Test
	void theTableReaderReadsForeignKeysFromTheCatalog() {
		assertInstanceOf(SybaseForeignKeyConstraintReader.class,
				new SybaseTableReader(DialectHolder.defaultDialect).getForeignKeyConstraintReader());
	}

	/** The rows as {@code aseForeignKeyConstraints.sql} returned them on ASE 16.0 SP03. */
	@Test
	void readsEveryKeyWithItsNameAndColumnPairsInOneQuery() {
		int[] queries = { 0 };
		var reader = new SybaseForeignKeyConstraintReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				queries[0]++;
				SybaseReaderTestSupport.feed(h,
						List.of(row("fk_child1", "fk_named", "master", "dbo", "fk_parent", 1, "pb", "a"),
								row("fk_child1", "fk_named", "master", "dbo", "fk_parent", 2, "pa", "b"),
								row("fk_child2", "fk_child2_pu_1561053566", "master", "dbo", "fk_parent", 1, "pu",
										"u"),
								row("fk_child3", "fk_remote", "other", null, "remote_parent", 1, "rid", "id")));
				return null;
			}
		};
		var keys = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, queries[0]);
		assertEquals(3, keys.size());
		var named = keys.get(0);
		assertEquals("fk_named", named.getName());
		assertEquals("fk_child1", named.getTableName());
		assertEquals(List.of("pb", "pa"), named.getColumns().stream().map(c -> c.getName()).toList());
		assertEquals(List.of("a", "b"), named.getRelatedColumns().stream().map(c -> c.getName()).toList());
		assertEquals("fk_parent", named.getRelatedTableName());
		assertEquals(CascadeRule.Restrict, named.getDeleteRule());
		assertEquals(CascadeRule.Restrict, named.getUpdateRule());
		assertEquals(Deferrability.NotDeferrable, named.getDeferrability());
		assertEquals("fk_child2_pu_1561053566", keys.get(1).getName());
		var remote = keys.get(2);
		assertEquals("other", remote.getRelatedTable().getCatalogName());
		assertEquals("remote_parent", remote.getRelatedTableName());
		assertTrue(remote.getRelatedTable().getSchemaName() == null);
	}
}
