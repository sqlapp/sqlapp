/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryBulkInsertExecutor;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryBulkUpsertExecutor;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQuerySetBasedMigrationSnapshotExecutor;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryFunctionReader;
import dev.sqlapp.data.db.dialect.bigquery.model.BigQueryMigrationModelExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;

/**
 * Live checks of object kinds, properties and write paths on Google Cloud
 * BigQuery. The tests that need DML are skipped unless
 * {@code SQLAPP_BIGQUERY_ALLOW_DML=true}, because the BigQuery Sandbox has no
 * DML.
 */
@Execution(ExecutionMode.CONCURRENT)
class BigQueryWriteIntegrationTest {

	private final String dataset = System.getenv("SQLAPP_BIGQUERY_DATASET");
	private final String prefix = "sqlapp_wr_" + Long.toString(System.nanoTime(), 36) + "_";
	private final Map<String, String> created = new LinkedHashMap<>();
	private Connection conn;
	private Dialect dialect;

	@BeforeEach
	void open() throws Exception {
		conn = BigQueryIntegrationTest.openConnection("");
		dialect = DialectResolver.getInstance().getDialect(conn);
	}

	@AfterEach
	void dropCreatedObjects() throws Exception {
		final List<String> names = new ArrayList<>(created.keySet());
		try (Connection connection = conn) {
			for (int i = names.size() - 1; i >= 0; i--) {
				execute("DROP " + created.get(names.get(i)) + " IF EXISTS " + names.get(i));
			}
		}
	}

	private static void requireDml() {
		assumeTrue("true".equalsIgnoreCase(System.getenv("SQLAPP_BIGQUERY_ALLOW_DML")),
				"Set SQLAPP_BIGQUERY_ALLOW_DML=true outside the BigQuery Sandbox");
	}

	private String name(final String kind, final String suffix) {
		final String name = "`" + dataset + "`.`" + prefix + suffix + "`";
		created.put(name, kind);
		return name;
	}

	private void execute(final String sql) throws SQLException {
		try (Statement statement = conn.createStatement()) {
			statement.execute(sql);
		}
	}

	private String query(final String sql) throws SQLException {
		final StringBuilder result = new StringBuilder();
		try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				result.append('(');
				for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
					result.append(i > 1 ? "," : "").append(rs.getString(i));
				}
				result.append(')');
			}
		}
		return result.toString();
	}

	private Schema readSchema() {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(dataset);
		return reader.getAllFull(conn).get(0);
	}

	private void apply(final List<SqlOperation> operations) throws SQLException {
		for (SqlOperation operation : operations) {
			execute(operation.getSqlText());
		}
	}

	private void apply(final DbObject<?> object, final SqlType type) throws SQLException {
		apply(dialect.createSqlFactoryRegistry().createSql(object, type));
	}

	private void apply(final DbObjectDifference difference) throws SQLException {
		apply(dialect.createSqlFactoryRegistry().createSql(difference));
	}

	@Test
	void roundTripsOptionsConstraintsAndSpecialObjects() throws Exception {
		final String parent = name("TABLE", "parent");
		final String source = name("TABLE", "src");
		name("TABLE", "dst");
		final String view = name("VIEW", "view");
		name("VIEW", "view2");
		final String mv = name("MATERIALIZED VIEW", "mv");
		final String snapshot = name("SNAPSHOT TABLE", "snap");
		final String tvf = name("TABLE FUNCTION", "tvf");
		final String agg = name("FUNCTION", "agg");
		execute("CREATE TABLE " + parent + " (id INT64 NOT NULL, PRIMARY KEY (id) NOT ENFORCED)");
		execute("CREATE TABLE " + source + " (id INT64 NOT NULL, pid INT64"
				+ ", n NUMERIC OPTIONS(rounding_mode='ROUND_HALF_EVEN', description='it\\'s'), dt DATETIME"
				+ ", CONSTRAINT fk1 FOREIGN KEY (pid) REFERENCES " + parent + "(id) NOT ENFORCED)"
				+ " PARTITION BY DATETIME_TRUNC(dt, MONTH) CLUSTER BY id"
				+ " OPTIONS(description='a \\\\ b\\n\\'c\\' \\u0001', require_partition_filter=true"
				+ ", partition_expiration_days=30, labels=[('k', 'v')])");
		execute("CREATE VIEW " + view + " (a OPTIONS(description='col a'), b) AS SELECT 1, 2");
		execute("CREATE MATERIALIZED VIEW " + mv + " AS SELECT id, COUNT(*) AS c FROM " + parent + " GROUP BY id");
		execute("CREATE SNAPSHOT TABLE " + snapshot + " CLONE " + parent);
		execute("CREATE TABLE FUNCTION " + tvf + "(x INT64) AS SELECT x AS y");
		execute("CREATE AGGREGATE FUNCTION " + agg + "(x FLOAT64) RETURNS FLOAT64 AS (SUM(x))");

		final Schema schema = readSchema();
		final Table read = schema.getTables().get(prefix + "src");
		assertEquals("a \\ b\n'c' \u0001", read.getRemarks());
		assertEquals("true", read.getSpecifics().get("bigquery.option.require_partition_filter"));
		assertEquals("fk1", read.getConstraints().getForeignKeyConstraints().get(0).getName());
		assertEquals("ROUND_HALF_EVEN",
				read.getColumns().get("n").getSpecifics().get(BigQueryColumnReader.ROUNDING_MODE));

		// Recreate the table under another name: no property may differ.
		final Table copy = read.clone();
		copy.setName(prefix + "dst");
		copy.setDefinition((String) null);
		apply(copy, SqlType.CREATE);
		final Table readCopy = readSchema().getTables().get(prefix + "dst");
		final Table sameName = readCopy.clone();
		sameName.setName(read.getName());
		assertEquals(List.of(), dialect.createSqlFactoryRegistry().createSql(read.diff(sameName)).stream()
				.map(SqlOperation::getSqlText).toList());

		// ALTER: a column with a default, changed options, dropped foreign key.
		final Table target = readCopy.clone();
		target.getColumns().add(new Column("added").setDataType(DataType.BIGINT).setDefaultValue("7"));
		target.getSpecifics().put("bigquery.option.partition_expiration_days", "7");
		target.getSpecifics().remove("bigquery.option.labels");
		target.getConstraints().remove(target.getConstraints().getForeignKeyConstraints().get(0));
		apply(readCopy.diff(target));
		final Table altered = readSchema().getTables().get(prefix + "dst");
		assertEquals("7", altered.getColumns().get("added").getDefaultValue());
		assertTrue(altered.getSpecifics().get("bigquery.option.partition_expiration_days").startsWith("7"));
		assertNull(altered.getSpecifics().get("bigquery.option.labels"));
		assertTrue(altered.getConstraints().getForeignKeyConstraints().isEmpty());

		final var viewCopy = schema.getViews().get(prefix + "view").clone();
		viewCopy.setName(prefix + "view2");
		apply(viewCopy, SqlType.CREATE);
		assertEquals("(1,2)", query("SELECT a, b FROM " + view.replace("_view`", "_view2`")));
		assertEquals("col a", readSchema().getViews().get(prefix + "view2").getColumns().get("a").getRemarks());

		final var tableFunction = schema.getFunctions().get(prefix + "tvf");
		assertEquals(BigQueryFunctionReader.TABLE_FUNCTION,
				tableFunction.getSpecifics().get(BigQueryFunctionReader.ROUTINE_TYPE));
		final var aggregate = schema.getFunctions().get(prefix + "agg");
		assertNotNull(aggregate);
		final Table snapshotTable = schema.getTables().get(prefix + "snap");
		final var materializedView = schema.getMaterializedViews().get(prefix + "mv");
		for (DbObject<?> object : List.of(tableFunction, aggregate, materializedView)) {
			apply(object, SqlType.DROP);
			apply(object, SqlType.CREATE);
			apply(object, SqlType.DROP);
		}
		apply(snapshotTable, SqlType.DROP);
		final Schema after = readSchema();
		assertNull(after.getTables().get(prefix + "snap"));
		assertNull(after.getMaterializedViews().get(prefix + "mv"));
		assertNull(after.getFunctions().get(prefix + "tvf"));
	}

	private Table table(final String suffix, final Column... columns) {
		final Table table = new Table(prefix + suffix).setSchemaName(dataset);
		table.setDialect(dialect);
		for (Column column : columns) {
			table.getColumns().add(column);
		}
		return table;
	}

	private static Row addRow(final Table table, final Object... values) {
		final Row row = table.newRow();
		for (int i = 0; i < values.length; i++) {
			row.put(i, values[i]);
		}
		table.getRows().add(row);
		return row;
	}

	@Test
	void bulkInsertKeepsTheValuesOfEveryScalarType() throws Exception {
		requireDml();
		final String target = name("TABLE", "types");
		final Table table = table("types", new Column("i").setDataType(DataType.BIGINT),
				new Column("f").setDataType(DataType.DOUBLE), new Column("n").setDataType(DataType.NUMERIC),
				new Column("bn").setDataType(DataType.DECIMAL), new Column("b").setDataType(DataType.BOOLEAN),
				new Column("s").setDataType(DataType.VARCHAR), new Column("y").setDataType(DataType.VARBINARY),
				new Column("d").setDataType(DataType.DATE), new Column("t").setDataType(DataType.TIME),
				new Column("dt").setDataType(DataType.DATETIME), new Column("ts").setDataType(DataType.TIMESTAMP),
				new Column("j").setDataType(DataType.JSON), new Column("iv").setDataType(DataType.INTERVAL),
				new Column("g").setDataType(DataType.GEOGRAPHY));
		apply(table, SqlType.CREATE);
		addRow(table, Long.MAX_VALUE, 1.5, new BigDecimal("1.5"),
				new BigDecimal("12345678901234567890123456789012345.123456789"), true, "it's \\ \n日本",
				new byte[] { 0, 10, (byte) 255 }, LocalDate.of(1600, 1, 2), LocalTime.of(1, 2, 3, 456789000),
				LocalDateTime.of(2024, 1, 2, 3, 4, 5, 678901000), Instant.parse("2024-01-02T03:04:05.678901Z"),
				"{\"a\":1}", "P1Y2M-3DT4H5M6.5S", "POINT(1 2)");
		table.getRows().add(table.newRow());
		assertEquals(2, new BigQueryBulkInsertExecutor(dialect).execute(conn, table, BulkOption.defaults()));

		// Values read through the type handlers must be writable again.
		final Table again = table.clone();
		again.setDialect(dialect);
		again.getRows().clear();
		try (Statement statement = conn.createStatement();
				ResultSet rs = statement.executeQuery("SELECT * FROM " + target + " WHERE i IS NOT NULL")) {
			assertTrue(rs.next());
			final Object[] values = new Object[again.getColumns().size()];
			for (int i = 0; i < values.length; i++) {
				final Column column = again.getColumns().get(i);
				values[i] = dialect.getDbDataType(column).getJdbcTypeHandler().getObject(rs, i + 1, column);
			}
			addRow(again, values);
		}
		assertEquals(1, new BigQueryBulkInsertExecutor(dialect).execute(conn, again, BulkOption.defaults()));
		final String row = "(9223372036854775807,1.5,1.5,12345678901234567890123456789012345.123456789,true,it's \\ \n日本,000aff,"
				+ "1600-01-02,01:02:03.456789,2024-01-02T03:04:05.678901,2024-01-02 03:04:05.678901+00,{\"a\":1},"
				+ "1-2 -3 4:5:6.500,POINT(1 2))";
		assertEquals(row + row, query("SELECT i, f, n, bn, b, s, TO_HEX(y), CAST(d AS STRING), CAST(t AS STRING), "
				+ "REPLACE(CAST(dt AS STRING), ' ', 'T'), CAST(ts AS STRING), TO_JSON_STRING(j), CAST(iv AS STRING), "
				+ "ST_ASTEXT(g) FROM " + target + " WHERE i IS NOT NULL"));
	}

	@Test
	void upsertsAndMergesIncrementally() throws Exception {
		requireDml();
		final String target = name("TABLE", "upsert");
		final Table table = table("upsert", new Column("id").setDataType(DataType.BIGINT).setNotNull(true),
				new Column("s").setDataType(DataType.VARCHAR), new Column("n").setDataType(DataType.BIGINT));
		final UniqueConstraint pk = new UniqueConstraint("pk", true);
		pk.getColumns().add(table.getColumns().get("id"));
		table.getConstraints().add(pk);
		apply(table, SqlType.CREATE);
		execute("INSERT INTO " + target + " VALUES (1, 'old', 1), (3, 'kept', 3)");
		addRow(table, 1L, "new", null);
		addRow(table, 2L, "added", 2L);
		assertEquals(2, new BigQueryBulkUpsertExecutor(dialect).execute(conn, table,
				BulkUpsertOption.builder().useTransaction(false).build()));
		assertEquals("(1,new,null)(2,added,2)(3,kept,3)", query("SELECT * FROM " + target + " ORDER BY id"));
		apply(table, SqlType.DELETE_ALL);
		assertEquals("(0)", query("SELECT COUNT(*) FROM " + target));

		final String modelTable = name("TABLE", "model");
		final var model = new MigrationModel(prefix + "model", dataset, "SELECT 1 AS id, 'a' AS s",
				MigrationModel.Materialization.INCREMENTAL, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.BIGINT, null, null, false),
						new MigrationModelColumn("s", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
		final var executor = new BigQueryMigrationModelExecutor(dialect);
		executor.materializeIncremental(conn, model, model.sql(), false, "fp1");
		assertEquals("fp1", executor.incrementalState(conn, model).fingerprint());
		executor.materializeIncremental(conn, model, "SELECT 1 AS id, 'b' AS s UNION ALL SELECT 2, 'c'", true, "fp2");
		assertEquals("(1,b)(2,c)", query("SELECT * FROM " + modelTable + " ORDER BY id"));
		assertEquals("fp2", executor.incrementalState(conn, model).fingerprint());
	}

	@Test
	void dropsPartitionsOfATableThatRequiresAFilter() throws Exception {
		requireDml();
		final String[][] cases = { { "DATE", "d", "20240102" }, { "DATE", "DATE_TRUNC(d, MONTH)", "202401" },
				{ "TIMESTAMP", "DATE(d)", "20240102" }, { "DATETIME", "DATETIME_TRUNC(d, MONTH)", "202401" } };
		for (int i = 0; i < cases.length; i++) {
			final String target = name("TABLE", "part" + i);
			execute("CREATE TABLE " + target + " (d " + cases[i][0] + ") PARTITION BY " + cases[i][1]
					+ " OPTIONS(require_partition_filter=true)");
			execute("INSERT INTO " + target + " VALUES ('2024-01-02'), ('2024-03-02')");
			final Table table = new Table(prefix + "part" + i).setSchemaName(dataset);
			table.getSpecifics().put("bigquery.partition_by", cases[i][1]);
			apply(dialect.createPartitionDdlFactory().dropPartition(table, new Table(cases[i][2])));
			assertEquals("(2024-03-02)",
					query("SELECT CAST(DATE(d) AS STRING) FROM " + target + " WHERE d > '2000-01-01'"), cases[i][1]);
		}
	}

	@Test
	void keepsSlowlyChangingHistoryInASession() throws Exception {
		requireDml();
		final String target = name("TABLE", "history");
		execute("CREATE TABLE " + target + " (id INT64, label STRING, vf TIMESTAMP, vt TIMESTAMP, cur BOOL)");
		final Table table = table("history", new Column("id").setDataType(DataType.BIGINT),
				new Column("label").setDataType(DataType.VARCHAR), new Column("vf").setDataType(DataType.TIMESTAMP),
				new Column("vt").setDataType(DataType.TIMESTAMP), new Column("cur").setDataType(DataType.BOOLEAN));
		final var definition = new MigrationSnapshotDefinition("h", prefix + "history", List.of("id"),
				List.of("label"), "vf", "vt", "cur", true);
		try (Connection session = BigQueryIntegrationTest.openConnection("EnableSession=1;")) {
			final var executor = new BigQuerySetBasedMigrationSnapshotExecutor(dialect);
			executor.execute(session, table, definition, Instant.parse("2024-01-01T00:00:00Z"),
					List.of(Map.of("id", 1L, "label", "a"), Map.of("id", 2L, "label", "b")), 100);
			final var result = executor.execute(session, table, definition, Instant.parse("2024-02-01T00:00:00Z"),
					List.of(Map.of("id", 1L, "label", "a2")), 100);
			assertEquals(2, result.expiredRows());
			assertEquals(1, result.insertedRows());
		}
		assertEquals("(1,a,false)(1,a2,true)(2,b,false)",
				query("SELECT id, label, cur FROM " + target + " ORDER BY id, vf"));
	}
}
