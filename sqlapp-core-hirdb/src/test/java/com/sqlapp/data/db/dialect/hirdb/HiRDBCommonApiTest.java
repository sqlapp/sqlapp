/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

class HiRDBCommonApiTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void createsTemporaryTablesThroughCommonApiWithoutChangingSource() {
		var table = table();
		var originalType = table.getTableType();
		var index = new com.sqlapp.data.schemas.Index("IX_STAGE");
		table.getIndexes().add(index);
		index.getColumns().add("ID");
		var operations = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE_TEMPORARY);
		assertEquals(SqlType.CREATE_TEMPORARY, operations.getFirst().getSqlType());
		assertTrue(operations.getFirst().getSqlText().startsWith("CREATE GLOBAL TEMPORARY TABLE APP.STAGE"));
		assertTrue(operations.getFirst().getSqlText().endsWith("ON COMMIT PRESERVE ROWS"));
		assertEquals(2, operations.size());
		assertTrue(operations.getLast().getSqlText().contains("ON APP.STAGE"));
		assertEquals(originalType, table.getTableType());
		assertFalse(table.getSpecifics().containsKey("hirdb.TMP_COMMIT_ROWS"));
		assertSame(table, index.getTable());
	}

	@Test
	void sharesTemporaryNamesAcrossCreateAndClearIncludingSchemaAndQuoting() {
		var table = table().setName("ORDER DETAILS");
		var registry = dialect.createSqlFactoryRegistry();
		for (SqlType type : new SqlType[] { SqlType.CREATE_TEMPORARY, SqlType.TRUNCATE_TEMPORARY }) {
			SqlFactory<Table> factory = registry.getSqlFactory(table, type);
			factory.getOptions().setDecorateSchemaName(true);
			factory.getTableOptions().setTemporaryTableNamePrefix(t -> "TMP_");
			factory.getTableOptions().setTemporaryTableNameSuffix(t -> "_X");
			var operation = factory.createSql(table).getFirst();
			assertEquals(type, operation.getSqlType());
			assertTrue(operation.getSqlText().contains("APP.\"TMP_ORDER DETAILS_X\""), operation.getSqlText());
			if (type == SqlType.TRUNCATE_TEMPORARY)
				assertEquals("DELETE FROM APP.\"TMP_ORDER DETAILS_X\"", operation.getSqlText());
			factory.getOptions().setDecorateSchemaName(false);
			assertFalse(factory.createSql(table).getFirst().getSqlText().contains("APP."));
		}
		assertEquals("ORDER DETAILS", table.getName());
	}

	@Test
	void temporaryCommitLifetimeUsesCommonOptionsAndExplicitModelOverrides() {
		var table = table();
		SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.CREATE_TEMPORARY);
		factory.getTableOptions().setTempTableOnCommitPreserveRows(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().endsWith("ON COMMIT DELETE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
		assertTrue(factory.createSql(table).getFirst().getSqlText().endsWith("ON COMMIT PRESERVE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "invalid");
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(table));
	}

	@Test
	void commonTemporaryPathRetainsNativeValidation() {
		var table = table();
		var registry = dialect.createSqlFactoryRegistry();
		table.setTableSpaceName("DATA");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE_TEMPORARY));
		table.setTableSpaceName(null);
		table.getColumns().getFirst().setDataType(DataType.SQLXML);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE_TEMPORARY));
		table.getColumns().getFirst().setDataType(DataType.INT);
		registry.getOptions().setCreateIfNotExists(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE_TEMPORARY));
	}

	@Test
	void usesNativeExclusiveLockAndRejectsIgnoredTemporaryLocks() {
		var table = table();
		var registry = dialect.createSqlFactoryRegistry();
		var operation = registry.createSql(table, SqlType.LOCK).getFirst();
		assertEquals("LOCK TABLE APP.STAGE IN EXCLUSIVE MODE", operation.getSqlText());
		assertEquals(SqlType.LOCK, operation.getSqlType());
		table.setName("ORDER DETAILS");
		assertEquals("LOCK TABLE APP.\"ORDER DETAILS\" IN EXCLUSIVE MODE",
				registry.createSql(table, SqlType.LOCK).getFirst().getSqlText());
		table.setTableType(Table.TableType.Temporary);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.LOCK));
	}

	@Test
	void validatesNamesAndReportsPersistentTemporaryDefinitions() {
		assertFalse(dialect.isTemporaryTableSessionDrop());
		var table = table().setName(" ");
		for (SqlType type : new SqlType[] { SqlType.CREATE_TEMPORARY, SqlType.TRUNCATE_TEMPORARY, SqlType.LOCK })
			assertThrows(IllegalArgumentException.class,
					() -> dialect.createSqlFactoryRegistry().createSql(table, type));
	}

	@Test
	void capabilitiesMatchNativeReferentialActionsAndFunctionSignatures() {
		assertTrue(dialect.supportsFunctionOverload());
		assertFalse(dialect.supportsProcedureOverload());
		for (var rule : com.sqlapp.data.schemas.CascadeRule.values()) {
			boolean supported = rule == com.sqlapp.data.schemas.CascadeRule.None
					|| rule == com.sqlapp.data.schemas.CascadeRule.Cascade
					|| rule == com.sqlapp.data.schemas.CascadeRule.Restrict;
			assertEquals(supported, dialect.supportsRuleOnDelete(rule), rule.name());
			assertEquals(supported, dialect.supportsRuleOnUpdate(rule), rule.name());
		}
		assertFalse(dialect.supportsRuleOnDelete(null));
		assertFalse(dialect.supportsRuleOnUpdate(null));
	}

	@Test
	void migratedByteLengthColumnsRemainCreatableWithoutAnUnsupportedUnitClause() {
		var source = new Column("TEXT").setDataType(DataType.VARCHAR).setLength(20);
		var migrated = com.sqlapp.data.db.dialect.ColumnMigration.convert(source, dialect, dialect);
		assertTrue(migrated.diagnostics().stream().noneMatch(d -> d.isBlocking()));
		assertEquals(com.sqlapp.data.schemas.CharacterSemantics.Byte, migrated.candidate().getCharacterSemantics());
		var table = table();
		table.getColumns().add(migrated.candidate());
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("VARCHAR(20)"), sql);
		assertFalse(sql.contains("20 BYTE"), sql);
		assertNull(source.getCharacterSemantics());
		migrated.candidate().setCharacterSemantics(com.sqlapp.data.schemas.CharacterSemantics.Char);
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	private Table table() {
		var table = new Table("STAGE").setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		return table;
	}
}
