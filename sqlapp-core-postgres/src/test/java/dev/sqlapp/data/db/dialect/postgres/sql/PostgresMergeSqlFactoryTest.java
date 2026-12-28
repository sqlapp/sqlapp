/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.text.ParseException;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.DateUtils;

/**
 * MySQL用のAlterコマンドテスト
 * 
 * @author tatsuo satoh
 * 
 */
public class PostgresMergeSqlFactoryTest extends AbstractPostgresSqlFactoryTest {
	SqlFactory<Table> sqlFactory;

	@BeforeEach
	public void before() {
		sqlFactory = this.sqlFactoryRegistry.getSqlFactory(new Table(), SqlType.MERGE);
		sqlFactory.getTableOptions().setTableComment(t -> t.getDisplayName());
		sqlFactory.getTableOptions().setSelectColumnComment(c -> c.getDisplayName());
		sqlFactory.getTableOptions().setUpdateColumnComment(c -> c.getDisplayName());
		sqlFactory.getTableOptions().setInsertColumnComment(c -> c.getDisplayName());
	}

	@Test
	public void testMergeRow1() throws ParseException {
		final Table table1 = getTable1("tableA");
		sqlFactory.getTableOptions().setWithCoalesceAtUpdate(true);
		final List<SqlOperation> operations = sqlFactory.createSql(table1);
		final SqlOperation operation = CommonUtils.first(operations);
		final String expected = """
				INSERT INTO "tableA" /*テーブル名_tableA*/
				(
					cola /*カラムA*/
					, colb /*カラムB*/
					, created_at
					, updated_at
					, lock_version
				)
				VALUES
				(
					/*cola*/0
					, /*colb*/''
					, CURRENT_TIMESTAMP
					, COALESCE(/*updated_at*/CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
					, 0
				)
				ON CONFLICT ON CONSTRAINT "PK_tableA"
				DO UPDATE
					SET colb /*カラムB*/ = /*colb*/''
					, updated_at = COALESCE(/*updated_at*/CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
					, lock_version = COALESCE( EXCLUDED.lock_version, 0 ) + 1
					""";
		assertEquals(expected.trim(), operation.getSqlText().trim());
	}

	@Test
	public void testMergeRow2() throws ParseException {
		final Table table1 = getTable1("tableA");
		sqlFactory.getTableOptions().setWithCoalesceAtUpdate(false);
		final List<SqlOperation> operations = sqlFactory.createSql(table1);
		final SqlOperation operation = CommonUtils.first(operations);
		final String expected = """
				INSERT INTO "tableA" /*テーブル名_tableA*/
				(
					cola /*カラムA*/
					, colb /*カラムB*/
					, created_at
					, updated_at
					, lock_version
				)
				VALUES
				(
					/*cola*/0
					, /*colb*/''
					, CURRENT_TIMESTAMP
					, CURRENT_TIMESTAMP
					, 0
				)
				ON CONFLICT ON CONSTRAINT "PK_tableA"
				DO UPDATE
					SET colb /*カラムB*/ = /*colb*/''
					, updated_at = CURRENT_TIMESTAMP
					, lock_version = EXCLUDED.lock_version + 1
				""";
		assertEquals(expected.trim(), operation.getSqlText().trim());
	}

	@Test
	public void testMergeRowUpdatesOnlyUpdateableColumns() throws ParseException {
		final Table table1 = getTable1("tableA");
		sqlFactory.getTableOptions().setWithCoalesceAtUpdate(false);
		sqlFactory.getTableOptions().setUpdateableColumn(c -> c.getName().equals("colb"));
		final SqlOperation operation = CommonUtils.first(sqlFactory.createSql(table1));
		final String expected = """
				INSERT INTO "tableA" /*テーブル名_tableA*/
				(
					cola /*カラムA*/
					, colb /*カラムB*/
					, created_at
					, updated_at
					, lock_version
				)
				VALUES
				(
					/*cola*/0
					, /*colb*/''
					, CURRENT_TIMESTAMP
					, CURRENT_TIMESTAMP
					, 0
				)
				ON CONFLICT ON CONSTRAINT "PK_tableA"
				DO UPDATE
					SET colb /*カラムB*/ = /*colb*/''
				""";
		assertEquals(expected.trim(), operation.getSqlText().trim());
	}

	@Test
	public void testMergeRowInsertsOnlyInsertableColumns() throws ParseException {
		final Table table1 = getTable1("tableA");
		sqlFactory.getTableOptions().setWithCoalesceAtUpdate(false);
		sqlFactory.getTableOptions().setInsertableColumn(c -> !c.getName().equals("created_at"));
		final SqlOperation operation = CommonUtils.first(sqlFactory.createSql(table1));
		final String expected = """
				INSERT INTO "tableA" /*テーブル名_tableA*/
				(
					cola /*カラムA*/
					, colb /*カラムB*/
					, updated_at
					, lock_version
				)
				VALUES
				(
					/*cola*/0
					, /*colb*/''
					, CURRENT_TIMESTAMP
					, 0
				)
				ON CONFLICT ON CONSTRAINT "PK_tableA"
				DO UPDATE
					SET colb /*カラムB*/ = /*colb*/''
					, updated_at = CURRENT_TIMESTAMP
					, lock_version = EXCLUDED.lock_version + 1
				""";
		assertEquals(expected.trim(), operation.getSqlText().trim());
	}

	@Test
	public void testMergeRowWithoutUpdateableColumnsDoesNothing() throws ParseException {
		final Table table1 = getTable1("tableA");
		sqlFactory.getTableOptions().setUpdateableColumn(false);
		final String sql = CommonUtils.first(sqlFactory.createSql(table1)).getSqlText().trim();
		assertTrue(sql.endsWith("ON CONFLICT ON CONSTRAINT \"PK_tableA\"\nDO NOTHING"), sql);
	}

	private Table getTable1(final String tableName) throws ParseException {
		final Table table = getTable(tableName);
		Column column = new Column("cola").setDataType(DataType.INT);
		column.setDisplayName("カラムA");
		table.getColumns().add(column);
		column = new Column("colb").setDataType(DataType.VARCHAR).setLength(50);
		column.setDisplayName("カラムB");
		table.getColumns().add(column);
		column = new Column("created_at").setDataType(DataType.TIMESTAMP);
		table.getColumns().add(column);
		column = new Column("updated_at").setDataType(DataType.TIMESTAMP);
		table.getColumns().add(column);
		column = new Column("lock_version").setDataType(DataType.INT);
		table.getColumns().add(column);
		table.setPrimaryKey(table.getColumns().get("cola"));
		//
		final Row row = table.newRow();
		row.put("cola", 1);
		row.put("colb", "bvalue");
		row.put("created_at", DateUtils.parse("2016-01-12 12:32:30", "yyyy-MM-dd HH:mm:ss"));
		row.put("updated_at", DateUtils.parse("2016-12-31 12:32:30", "yyyy-MM-dd HH:mm:ss"));
		table.getRows().add(row);
		return table;
	}

	private Table getTable(final String tableName) {
		final Table table = new Table(tableName);
		table.setDisplayName("テーブル名_" + tableName);
		return table;
	}
}
