/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;

/**
 * Authorized live integration test against a BigQuery project/dataset.
 * Compatible with BigQuery Sandbox (uses DDL, SELECT, and INFORMATION_SCHEMA
 * only; no DML).
 */
class BigQueryIntegrationTest {

	private Connection openConnection() throws Exception {
		return openConnection("");
	}

	static Connection openConnection(final String properties) throws Exception {
		final String project = System.getenv("SQLAPP_BIGQUERY_PROJECT");
		final String dataset = System.getenv("SQLAPP_BIGQUERY_DATASET");
		final String accessToken = System.getenv("SQLAPP_BIGQUERY_ACCESS_TOKEN");
		final String credentials = System.getenv("SQLAPP_BIGQUERY_CREDENTIALS");
		final String oauthType = System.getenv("SQLAPP_BIGQUERY_OAUTH_TYPE");
		final String location = System.getenv("SQLAPP_BIGQUERY_LOCATION");

		final StringBuilder url = new StringBuilder(
				"jdbc:bigquery://https://www.googleapis.com/bigquery/v2:443;ProjectId=").append(project)
				.append(";DefaultDataset=").append(dataset).append(';');
		if (location != null && !location.isBlank()) {
			url.append("Location=").append(location).append(';');
		}
		if (accessToken != null && !accessToken.isBlank()) {
			url.append("OAuthType=2;OAuthAccessToken=").append(accessToken).append(';');
		} else if (credentials != null && !credentials.isBlank()) {
			url.append("OAuthType=0;OAuthPvtKeyPath=").append(credentials).append(';');
		} else {
			url.append("OAuthType=").append((oauthType != null && !oauthType.isBlank()) ? oauthType : "3").append(';');
		}
		return DriverManager.getConnection(url.append(properties).toString());
	}

	@Test
	void resolvesDialectAndRoundTripsMetadataAndDdl() throws Exception {
		final String dataset = System.getenv("SQLAPP_BIGQUERY_DATASET");
		final long suffix = System.currentTimeMillis();
		final String parentName = "sqlapp_it_parent_" + suffix;
		final String childName = "sqlapp_it_child_" + suffix;
		final String viewName = "sqlapp_it_view_" + suffix;
		final String funcName = "sqlapp_it_fn_" + suffix;
		final String procName = "sqlapp_it_sp_" + suffix;
		final String modelTableName = "sqlapp_it_m_tbl_" + suffix;
		final String modelViewName = "sqlapp_it_m_vw_" + suffix;
		final String mvName = "sqlapp_it_mv_" + suffix;
		final String stageName = "sqlapp_it_stage_" + suffix;
		final String compParentName = "sqlapp_it_cp_" + suffix;
		final String compChildName = "sqlapp_it_cc_" + suffix;

		try (Connection conn = openConnection()) {
			final Dialect resolved = DialectResolver.getInstance().getDialect(conn);
			assertInstanceOf(BigQuery.class, resolved);

			final Table parent = new Table(parentName);
			parent.setSchemaName(dataset);
			parent.setRemarks("Parent test table");
			final Column parentId = new Column("id").setDataType(DataType.BIGINT).setNotNull(true)
					.setRemarks("Parent PK");
			final Column parentLabel = new Column("label").setDataType(DataType.VARCHAR);
			parent.getColumns().add(parentId);
			parent.getColumns().add(parentLabel);
			final UniqueConstraint parentPk = new UniqueConstraint("pk_" + parentName, true);
			parentPk.getColumns().add(parentId);
			parent.getConstraints().add(parentPk);

			final Table child = new Table(childName);
			child.setSchemaName(dataset);
			child.setRemarks("Child test table");
			final Column childId = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
			final Column refId = new Column("parent_id").setDataType(DataType.BIGINT).setNotNull(true);
			final Column eventDate = new Column("event_date").setDataType(DataType.DATE).setNotNull(true);
			eventDate.getSpecifics().put(BigQueryColumnReader.IS_PARTITIONING_COLUMN, "YES");
			final Column tags = new Column("tags").setDataType(DataType.VARCHAR).setArrayDimension(1);
			final Column payload = new Column("payload").setDataType(DataType.JSON);
			refId.getSpecifics().put(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION, "1");
			child.getColumns().add(childId);
			child.getColumns().add(refId);
			child.getColumns().add(eventDate);
			child.getColumns().add(tags);
			child.getColumns().add(payload);
			final UniqueConstraint childPk = new UniqueConstraint("pk_" + childName, true);
			childPk.getColumns().add(childId);
			child.getConstraints().add(childPk);
			child.getConstraints().add(new ForeignKeyConstraint("fk_" + childName, refId, parentId));
			child.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, "event_date");

			final View view = new View(viewName);
			view.setSchemaName(dataset);
			view.setRemarks("Child summary view");
			view.setStatement("SELECT id, parent_id, event_date FROM `" + dataset + "`.`" + childName + "`");

			try {
				executeDdl(conn, resolved, parent);
				executeDdl(conn, resolved, child);
				executeDdl(conn, resolved, view);

				// Verify ALTER TABLE generated from schema diff on live BigQuery
				final Table alteredParent = parent.clone();
				alteredParent.setRemarks("Parent test table v2");
				alteredParent.getColumns().add(new Column("extra_note").setDataType(DataType.VARCHAR).setRemarks("Added col"));
				final var diff = parent.diff(alteredParent);
				final var alterFactory = resolved.createSqlFactoryRegistry().getSqlFactory(diff);
				alterFactory.getOptions().setDecorateSchemaName(true);
				try (Statement st = conn.createStatement()) {
					for (SqlOperation op : alterFactory.createDiffSql(diff)) {
						st.execute(op.getSqlText());
					}
					st.execute("CREATE FUNCTION `" + dataset + "`.`" + funcName
							+ "`(x INT64, label STRING) RETURNS STRING AS (CONCAT(label, ':', CAST(x AS STRING)))");
					st.execute("CREATE PROCEDURE `" + dataset + "`.`" + procName
							+ "`(IN p_id INT64, OUT p_msg STRING) BEGIN SET p_msg = CAST(p_id AS STRING); END");
					st.execute("CREATE MATERIALIZED VIEW `" + dataset + "`.`" + mvName
							+ "` OPTIONS(description='Child count MV') AS SELECT parent_id, COUNT(*) AS cnt FROM `"
							+ dataset + "`.`" + childName + "` GROUP BY parent_id");
					st.execute("CREATE TABLE `" + dataset + "`.`" + compParentName
							+ "` (z_tenant INT64 NOT NULL, a_item STRING(64) NOT NULL, PRIMARY KEY (z_tenant, a_item) NOT ENFORCED)");
					st.execute("CREATE TABLE `" + dataset + "`.`" + compChildName
							+ "` (id INT64 NOT NULL, ref_tenant INT64, ref_item STRING(64), "
							+ "CONSTRAINT fk_comp FOREIGN KEY (ref_tenant, ref_item) REFERENCES `" + dataset + "`.`"
							+ compParentName + "` (z_tenant, a_item) NOT ENFORCED)");
				}

				// Verify ALTER VIEW generated from schema diff on live BigQuery
				final View alteredView = (View) view.clone();
				alteredView.setRemarks("Child summary view v2");
				final var viewDiff = view.diff(alteredView);
				final var alterViewFactory = resolved.createSqlFactoryRegistry().getSqlFactory(viewDiff);
				alterViewFactory.getOptions().setDecorateSchemaName(true);
				try (Statement st = conn.createStatement()) {
					for (SqlOperation op : alterViewFactory.createDiffSql(viewDiff)) {
						st.execute(op.getSqlText());
					}
				}

				final CatalogReader catalogReader = resolved.getCatalogReader();
				final var schemaReader = catalogReader.getSchemaReader();
				schemaReader.setSchemaName(dataset);
				final List<Schema> schemas = schemaReader.getAllFull(conn);
				assertEquals(1, schemas.size(), "Expected single dataset " + dataset);
				final Schema readSchema = schemas.get(0);
				assertNotNull(readSchema, "Expected dataset " + dataset + " in catalog");

				final Table readParent = readSchema.getTables().get(parentName);
				assertNotNull(readParent, "Expected parent table " + parentName);
				assertEquals("Parent test table v2", readParent.getRemarks());
				assertEquals(DataType.BIGINT, readParent.getColumns().get("id").getDataType());
				assertTrue(readParent.getColumns().get("id").isNotNull());
				assertEquals("Parent PK", readParent.getColumns().get("id").getRemarks());
				assertNotNull(readParent.getColumns().get("extra_note"));
				assertEquals("Added col", readParent.getColumns().get("extra_note").getRemarks());
				assertNotNull(readParent.getConstraints().getPrimaryKeyConstraint());
				assertEquals(Boolean.FALSE, readParent.getConstraints().getPrimaryKeyConstraint().getEnforced());

				final Table readChild = readSchema.getTables().get(childName);
				assertNotNull(readChild, "Expected child table " + childName);
				assertEquals("Child test table", readChild.getRemarks());
				assertEquals(DataType.VARCHAR, readChild.getColumns().get("tags").getDataType());
				assertEquals(1, readChild.getColumns().get("tags").getArrayDimension());
				assertEquals(DataType.JSON, readChild.getColumns().get("payload").getDataType());
				assertEquals("YES",
						readChild.getColumns().get("event_date").getSpecifics().get(BigQueryColumnReader.IS_PARTITIONING_COLUMN));
				assertEquals("1",
						readChild.getColumns().get("parent_id").getSpecifics().get(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION));
				assertFalse(readChild.getConstraints().getForeignKeyConstraints().isEmpty());
				assertEquals(Boolean.FALSE,
						readChild.getConstraints().getForeignKeyConstraints().get(0).getEnforced());

				final View readView = readSchema.getViews().get(viewName);
				assertNotNull(readView, "Expected view " + viewName);
				assertEquals("Child summary view v2", readView.getRemarks());
				assertNotNull(readView.getStatement());
				assertTrue(String.join("\n", readView.getStatement()).contains(childName));

				final var readMv = readSchema.getMaterializedViews().get(mvName);
				assertNotNull(readMv, "Expected materialized view " + mvName);
				assertEquals("Child count MV", readMv.getRemarks());
				assertFalse(readMv.getDefinition().isEmpty());

				// Verify composite FK 1-to-1 column pairing (no Cartesian multiplication) and STRING(64) length
				final Table readCompParent = readSchema.getTables().get(compParentName);
				assertNotNull(readCompParent);
				assertEquals(64L, readCompParent.getColumns().get("a_item").getLength());
				final Table readCompChild = readSchema.getTables().get(compChildName);
				assertNotNull(readCompChild);
				assertEquals(1, readCompChild.getConstraints().getForeignKeyConstraints().size());
				final var compFk = readCompChild.getConstraints().getForeignKeyConstraints().get(0);
				assertEquals(2, compFk.getColumns().size());
				assertEquals("ref_tenant", compFk.getColumns().get(0).getName());
				assertEquals("ref_item", compFk.getColumns().get(1).getName());
				assertEquals(2, compFk.getRelatedColumns().size());
				assertEquals("z_tenant", compFk.getRelatedColumns().get(0).getName());
				assertEquals("a_item", compFk.getRelatedColumns().get(1).getName());

				final var readFn = readSchema.getFunctions().get(funcName);
				assertNotNull(readFn, "Expected function " + funcName);
				assertEquals(2, readFn.getArguments().size());
				assertEquals("x", readFn.getArguments().get(0).getName());
				assertEquals(DataType.BIGINT, readFn.getArguments().get(0).getDataType());
				assertEquals("label", readFn.getArguments().get(1).getName());
				assertEquals(DataType.VARCHAR, readFn.getArguments().get(1).getDataType());

				final var readProc = readSchema.getProcedures().get(procName);
				assertNotNull(readProc, "Expected procedure " + procName);
				assertEquals(2, readProc.getArguments().size());
				assertEquals("p_id", readProc.getArguments().get(0).getName());
				assertEquals("p_msg", readProc.getArguments().get(1).getName());
				assertEquals(dev.sqlapp.jdbc.sql.ParameterDirection.Output, readProc.getArguments().get(1).getDirection());

				// Verify PARTITION BY expression extraction from INFORMATION_SCHEMA.TABLES.ddl
				assertNotNull(readChild.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY));

				// Verify BigQuery Transform executor (TABLE and VIEW materialization)
				final var executor = new dev.sqlapp.data.db.dialect.bigquery.model.BigQueryMigrationModelExecutor(resolved);
				final var tblModel = new dev.sqlapp.data.schemas.migration.MigrationModel(
						modelTableName, dataset, "SELECT 1 AS id, 'alpha' AS label",
						dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE, java.util.Map.of());
				executor.materialize(conn, tblModel, tblModel.sql());
				final var vwModel = new dev.sqlapp.data.schemas.migration.MigrationModel(
						modelViewName, dataset, "SELECT id, label FROM `" + dataset + "`.`" + modelTableName + "`",
						dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.VIEW, java.util.Map.of());
				executor.materialize(conn, vwModel, vwModel.sql());
				try (Statement st = conn.createStatement();
						var rs = st.executeQuery("SELECT id, label FROM `" + dataset + "`.`" + modelViewName + "`")) {
					assertTrue(rs.next());
					assertEquals(1L, rs.getLong(1));
					assertEquals("alpha", rs.getString(2));
				}

				// Verify atomic table publication (CREATE TABLE ... LIKE + CREATE OR REPLACE TABLE ... CLONE)
				final var pubProvider = new dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryTablePublicationProvider();
				final Table targetTbl = new Table(modelTableName).setSchemaName(dataset);
				final Table stageTbl = new Table(stageName).setSchemaName(dataset);
				pubProvider.createStage(conn, targetTbl, stageTbl);
				final var snaps = pubProvider.inspect(conn, List.of(targetTbl, stageTbl));
				final var expectedTarget = snaps.get(dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity(targetTbl));
				final var expectedStage = snaps.get(dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity(stageTbl));
				assertNotNull(expectedTarget);
				assertNotNull(expectedStage);
				pubProvider.publish(conn, targetTbl, stageTbl, expectedTarget, expectedStage);
				pubProvider.dropStage(conn, stageTbl, expectedStage.objectId());
			} finally {
				try (Statement st = conn.createStatement()) {
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + compChildName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + compParentName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + stageName + "`");
					st.execute("DROP MATERIALIZED VIEW IF EXISTS `" + dataset + "`.`" + mvName + "`");
					st.execute("DROP VIEW IF EXISTS `" + dataset + "`.`" + modelViewName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + modelTableName + "`");
					st.execute("DROP PROCEDURE IF EXISTS `" + dataset + "`.`" + procName + "`");
					st.execute("DROP FUNCTION IF EXISTS `" + dataset + "`.`" + funcName + "`");
					st.execute("DROP VIEW IF EXISTS `" + dataset + "`.`" + viewName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + childName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + parentName + "`");
				}
			}

			// Verify slow query report against INFORMATION_SCHEMA.JOBS_BY_PROJECT
			final var slowReader = resolved.createSlowQueryReader();
			assertNotNull(slowReader);
			final var report = slowReader.read(conn, dev.sqlapp.data.db.slowquery.SlowQueryReadOptions.defaults());
			assertEquals(dev.sqlapp.data.db.slowquery.SlowQuerySource.BIGQUERY_JOBS, report.source());
			assertFalse(report.complete());
			assertFalse(report.statements().isEmpty());
			final var noTextReport = slowReader.read(conn, new dev.sqlapp.data.db.slowquery.SlowQueryReadOptions(
					java.time.Duration.ofHours(1), 50, dev.sqlapp.data.db.slowquery.StatementTextMode.NONE,
					java.time.Duration.ofSeconds(60)));
			assertEquals(dev.sqlapp.data.db.slowquery.StatementTextStatus.NOT_REQUESTED,
					noTextReport.statements().get(0).textStatus());
		}
	}

	@Test
	void slowQueryReportCountsTheStatementsOfAScriptButNotTheScript() throws Exception {
		final String marker = "sqlapp_script_" + Long.toString(System.currentTimeMillis(), 36);
		try (Connection conn = openConnection()) {
			try (Statement st = conn.createStatement()) {
				st.execute("DECLARE " + marker + " INT64 DEFAULT 1; SELECT " + marker + " + 1 AS a; SELECT " + marker
						+ " + 2 AS a, 'x' AS b;");
			}
			final var reader = DialectResolver.getInstance().getDialect(conn).createSlowQueryReader();
			final var options = new dev.sqlapp.data.db.slowquery.SlowQueryReadOptions(java.time.Duration.ofMinutes(10),
					5000, dev.sqlapp.data.db.slowquery.StatementTextMode.MASKED, java.time.Duration.ofSeconds(60));
			List<String> texts = List.of();
			// The jobs view can lag behind the end of the job.
			for (int i = 0; i < 10 && texts.size() < 2; i++) {
				if (i > 0) {
					Thread.sleep(2000);
				}
				texts = reader.read(conn, options).statements().stream().map(s -> s.maskedText())
						.filter(t -> t != null && t.contains(marker)).toList();
			}
			assertTrue(texts.stream().filter(t -> t.startsWith("SELECT " + marker)).count() >= 2, texts.toString());
			assertTrue(texts.stream().noneMatch(t -> t.contains("DECLARE")), texts.toString());
		}
	}

	private void executeDdl(final Connection conn, final Dialect dialect, final Table table) throws Exception {
		final SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.CREATE);
		factory.getOptions().setDecorateSchemaName(true);
		final List<SqlOperation> ops = factory.createSql(table);
		try (Statement st = conn.createStatement()) {
			for (SqlOperation op : ops) {
				st.execute(op.getSqlText());
			}
		}
	}

	private void executeDdl(final Connection conn, final Dialect dialect, final View view) throws Exception {
		final SqlFactory<View> factory = dialect.createSqlFactoryRegistry().getSqlFactory(view, SqlType.CREATE);
		factory.getOptions().setDecorateSchemaName(true);
		final List<SqlOperation> ops = factory.createSql(view);
		try (Statement st = conn.createStatement()) {
			for (SqlOperation op : ops) {
				st.execute(op.getSqlText());
			}
		}
	}

	@Test
	void roundTripsAllDataTypesFromMetadataThroughCreateAndAlter() throws Exception {
		final String dataset = System.getenv("SQLAPP_BIGQUERY_DATASET");
		final long suffix = System.currentTimeMillis();
		final String srcName = "sqlapp_it_types_src_" + suffix;
		final String dstName = "sqlapp_it_types_dst_" + suffix;

		try (Connection conn = openConnection()) {
			final Dialect resolved = DialectResolver.getInstance().getDialect(conn);
			try {
				try (Statement st = conn.createStatement()) {
					st.execute("CREATE TABLE `" + dataset + "`.`" + srcName + "` ("
							+ "  c_int INT64 DEFAULT 0 NOT NULL OPTIONS(description='int col')"
							+ ", c_float FLOAT64"
							+ ", c_num NUMERIC"
							+ ", c_num_p NUMERIC(10)"
							+ ", c_num_ps NUMERIC(10, 2)"
							+ ", c_bignum BIGNUMERIC"
							+ ", c_bignum_ps BIGNUMERIC(48, 10)"
							+ ", c_bool BOOL DEFAULT TRUE"
							+ ", c_str STRING DEFAULT 'init'"
							+ ", c_str_ci STRING COLLATE 'und:ci' DEFAULT 'ci'"
							+ ", c_str_len STRING(64) NOT NULL"
							+ ", c_bytes BYTES"
							+ ", c_bytes_len BYTES(32)"
							+ ", c_date DATE"
							+ ", c_time TIME"
							+ ", c_dt DATETIME"
							+ ", c_ts TIMESTAMP DEFAULT CURRENT_TIMESTAMP()"
							+ ", c_interval INTERVAL"
							+ ", c_json JSON"
							+ ", c_geo GEOGRAPHY"
							+ ", c_range_date RANGE<DATE>"
							+ ", c_range_ts RANGE<TIMESTAMP>"
							+ ", c_arr_int ARRAY<INT64>"
							+ ", c_arr_str ARRAY<STRING(32)>"
							+ ", c_arr_num ARRAY<NUMERIC(10, 2)>"
							+ ", c_struct STRUCT<k STRING, v INT64>"
							+ ", c_arr_struct ARRAY<STRUCT<id INT64, name STRING>>"
							+ ", PRIMARY KEY (c_int) NOT ENFORCED"
							+ ") OPTIONS(description='All types source')");
				}

				// 1. Read metadata of src table
				final var schemaReader = resolved.getCatalogReader().getSchemaReader();
				schemaReader.setSchemaName(dataset);
				final Table readSrc = schemaReader.getAllFull(conn).get(0).getTables().get(srcName);
				assertNotNull(readSrc, "Expected source table " + srcName);
				assertEquals(27, readSrc.getColumns().size());

				// 2. Clone read metadata -> recreate as dstName using BigQueryCreateTableFactory
				final Table clonedForDst = readSrc.clone();
				clonedForDst.setName(dstName);
				clonedForDst.setDefinition((String) null);
				executeDdl(conn, resolved, clonedForDst);

				// 3. Read metadata of recreated dst table and verify every column matches src
				final var dstReader = resolved.getCatalogReader().getSchemaReader();
				dstReader.setSchemaName(dataset);
				final Table readDst = dstReader.getAllFull(conn).get(0).getTables().get(dstName);
				assertNotNull(readDst, "Expected recreated table " + dstName);
				assertEquals(readSrc.getColumns().size(), readDst.getColumns().size());
				assertEquals(readSrc.getRemarks(), readDst.getRemarks());
				for (Column srcCol : readSrc.getColumns()) {
					final Column dstCol = readDst.getColumns().get(srcCol.getName());
					assertNotNull(dstCol, "Missing column " + srcCol.getName());
					assertEquals(srcCol.getDataType(), dstCol.getDataType(), "DataType mismatch: " + srcCol.getName());
					assertEquals(srcCol.getLength(), dstCol.getLength(), "Length mismatch: " + srcCol.getName());
					assertEquals(srcCol.getScale(), dstCol.getScale(), "Scale mismatch: " + srcCol.getName());
					assertEquals(srcCol.getArrayDimension(), dstCol.getArrayDimension(),
							"ArrayDimension mismatch: " + srcCol.getName());
					assertEquals(srcCol.isNotNull(), dstCol.isNotNull(), "NotNull mismatch: " + srcCol.getName());
					assertEquals(srcCol.getDefaultValue(), dstCol.getDefaultValue(),
							"Default mismatch: " + srcCol.getName());
					assertEquals(srcCol.getCollation(), dstCol.getCollation(),
							"Collation mismatch: " + srcCol.getName());
					assertEquals(srcCol.getRemarks(), dstCol.getRemarks(), "Remarks mismatch: " + srcCol.getName());
					assertEquals(resolved.createSqlBuilder().typeDefinition(srcCol).toString(),
							resolved.createSqlBuilder().typeDefinition(dstCol).toString(),
							"Type SQL mismatch: " + srcCol.getName());
				}
				assertEquals("und:ci", readDst.getColumns().get("c_str_ci").getCollation());

				// Verify no-op diff between src and recreated dst produces 0 ALTER statements
				final Table noOpTarget = readDst.clone();
				noOpTarget.setName(srcName);
				final var noOpDiff = readSrc.diff(noOpTarget);
				final var noOpFactory = resolved.createSqlFactoryRegistry().getSqlFactory(noOpDiff);
				noOpFactory.getOptions().setDecorateSchemaName(true);
				assertTrue(noOpFactory.createDiffSql(noOpDiff).isEmpty(),
						() -> "Expected no-op diff, got: " + noOpFactory.createDiffSql(noOpDiff));

				// 4. Alter recreated table via schema diff (type widening, DROP NOT NULL, DEFAULT, remarks, ADD/DROP col)
				final Table target = readDst.clone();
				target.setRemarks("All types altered");
				target.getColumns().get("c_str_len").setLength(128L).setNotNull(false).setRemarks("widened");
				target.getColumns().get("c_str").setDefaultValue("'updated'");
				target.getColumns().get("c_bool").setDefaultValue(null);
				target.getColumns().remove("c_float");
				target.getColumns().add(new Column("c_added_num").setDataType(DataType.NUMERIC).setLength(12L)
						.setScale(3).setRemarks("added numeric"));

				final var diff = readDst.diff(target);
				final var alterFactory = resolved.createSqlFactoryRegistry().getSqlFactory(diff);
				alterFactory.getOptions().setDecorateSchemaName(true);
				final List<SqlOperation> alterOps = alterFactory.createDiffSql(diff);
				assertFalse(alterOps.isEmpty());
				try (Statement st = conn.createStatement()) {
					for (SqlOperation op : alterOps) {
						st.execute(op.getSqlText());
					}
				}

				// 5. Re-read altered table and verify all changes persisted
				final var afterReader = resolved.getCatalogReader().getSchemaReader();
				afterReader.setSchemaName(dataset);
				final Table readAfter = afterReader.getAllFull(conn).get(0).getTables().get(dstName);
				assertEquals("All types altered", readAfter.getRemarks());
				assertEquals(128L, readAfter.getColumns().get("c_str_len").getLength());
				assertFalse(readAfter.getColumns().get("c_str_len").isNotNull());
				assertEquals("widened", readAfter.getColumns().get("c_str_len").getRemarks());
				assertEquals("'updated'", readAfter.getColumns().get("c_str").getDefaultValue());
				assertEquals(null, readAfter.getColumns().get("c_bool").getDefaultValue());
				assertEquals(null, readAfter.getColumns().get("c_float"));
				final Column added = readAfter.getColumns().get("c_added_num");
				assertNotNull(added);
				assertEquals(DataType.NUMERIC, added.getDataType());
				assertEquals(12L, added.getLength());
				assertEquals(3, added.getScale());
				assertEquals("added numeric", added.getRemarks());
			} finally {
				try (Statement st = conn.createStatement()) {
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + dstName + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + srcName + "`");
				}
			}
		}
	}

	@Test
	void roundTripsPartitionedClusteredViewsAndRoutinesFromMetadata() throws Exception {
		final String dataset = System.getenv("SQLAPP_BIGQUERY_DATASET");
		final long suffix = System.currentTimeMillis();
		final String partSrc = "sqlapp_it_part_src_" + suffix;
		final String partDst = "sqlapp_it_part_dst_" + suffix;
		final String viewSrc = "sqlapp_it_vw_src_" + suffix;
		final String viewDst = "sqlapp_it_vw_dst_" + suffix;
		final String mvName = "sqlapp_it_mv_rt_" + suffix;
		final String fnName = "sqlapp_it_fn_rt_" + suffix;
		final String spName = "sqlapp_it_sp_rt_" + suffix;

		try (Connection conn = openConnection()) {
			final Dialect resolved = DialectResolver.getInstance().getDialect(conn);
			try {
				try (Statement st = conn.createStatement()) {
					st.execute("CREATE TABLE `" + dataset + "`.`" + partSrc + "` ("
							+ "  id INT64 NOT NULL"
							+ ", z_region STRING NOT NULL"
							+ ", a_tenant STRING NOT NULL"
							+ ", created_at TIMESTAMP NOT NULL"
							+ ") PARTITION BY DATE(created_at)"
							+ " CLUSTER BY z_region, a_tenant"
							+ " OPTIONS(description='Partitioned clustered source')");
					st.execute("CREATE VIEW `" + dataset + "`.`" + viewSrc
							+ "` OPTIONS(description='Source view') AS SELECT id, z_region FROM `" + dataset + "`.`"
							+ partSrc + "`");
					st.execute("CREATE MATERIALIZED VIEW `" + dataset + "`.`" + mvName
							+ "` OPTIONS(description='RT MV') AS SELECT z_region, COUNT(*) AS cnt FROM `" + dataset
							+ "`.`" + partSrc + "` GROUP BY z_region");
					st.execute("CREATE FUNCTION `" + dataset + "`.`" + fnName
							+ "`(x INT64) RETURNS STRING AS (CAST(x AS STRING))");
					st.execute("CREATE PROCEDURE `" + dataset + "`.`" + spName
							+ "`(IN x INT64, OUT y STRING) BEGIN SET y = CAST(x AS STRING); END");
				}

				final var schemaReader = resolved.getCatalogReader().getSchemaReader();
				schemaReader.setSchemaName(dataset);
				final Schema readSchema = schemaReader.getAllFull(conn).get(0);

				// 1. Partitioned + multi-column clustered table metadata -> recreate
				final Table readPart = readSchema.getTables().get(partSrc);
				assertNotNull(readPart);
				assertEquals("DATE(created_at)", readPart.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY));
				final var inspector = new dev.sqlapp.data.db.dialect.bigquery.partition.BigQueryPartitionInspector();
				assertTrue(inspector.validateTable(readPart, List.of()).isEmpty());
				assertEquals("DATE(created_at)", inspector.partitionExpression(readPart));

				final Table clonePart = readPart.clone();
				clonePart.setName(partDst);
				clonePart.setDefinition((String) null);
				executeDdl(conn, resolved, clonePart);

				// 2. View metadata -> recreate as new name
				final View readView = readSchema.getViews().get(viewSrc);
				assertNotNull(readView);
				final View cloneView = (View) readView.clone();
				cloneView.setName(viewDst);
				cloneView.setDefinition((String) null);
				executeDdl(conn, resolved, cloneView);

				// 3. MaterializedView / Function / Procedure metadata -> DROP & recreate from definition
				final var readMv = readSchema.getMaterializedViews().get(mvName);
				assertNotNull(readMv);
				final var readFn = readSchema.getFunctions().get(fnName);
				assertNotNull(readFn);
				assertEquals(DataType.VARCHAR, readFn.getReturning().getDataType());
				final var readSp = readSchema.getProcedures().get(spName);
				assertNotNull(readSp);

				try (Statement st = conn.createStatement()) {
					st.execute("DROP MATERIALIZED VIEW `" + dataset + "`.`" + mvName + "`");
					for (SqlOperation op : resolved.createSqlFactoryRegistry().createSql(readMv, SqlType.CREATE)) {
						st.execute(op.getSqlText());
					}
					st.execute("DROP FUNCTION `" + dataset + "`.`" + fnName + "`");
					for (SqlOperation op : resolved.createSqlFactoryRegistry().createSql(readFn, SqlType.CREATE)) {
						st.execute(op.getSqlText());
					}
					st.execute("DROP PROCEDURE `" + dataset + "`.`" + spName + "`");
					for (SqlOperation op : resolved.createSqlFactoryRegistry().createSql(readSp, SqlType.CREATE)) {
						st.execute(op.getSqlText());
					}
				}

				// 4. Re-read and verify all recreated objects
				final var verifyReader = resolved.getCatalogReader().getSchemaReader();
				verifyReader.setSchemaName(dataset);
				final Schema verified = verifyReader.getAllFull(conn).get(0);
				final Table verifiedPart = verified.getTables().get(partDst);
				assertNotNull(verifiedPart);
				assertEquals("DATE(created_at)",
						verifiedPart.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY));
				assertEquals("1", verifiedPart.getColumns().get("z_region").getSpecifics()
						.get(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION));
				assertEquals("2", verifiedPart.getColumns().get("a_tenant").getSpecifics()
						.get(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION));
				assertEquals("Partitioned clustered source", verifiedPart.getRemarks());

				final View verifiedView = verified.getViews().get(viewDst);
				assertNotNull(verifiedView);
				assertEquals("Source view", verifiedView.getRemarks());
				assertTrue(String.join("\n", verifiedView.getStatement()).contains(partSrc));

				assertNotNull(verified.getMaterializedViews().get(mvName));
				assertEquals("RT MV", verified.getMaterializedViews().get(mvName).getRemarks());
				assertNotNull(verified.getFunctions().get(fnName));
				assertEquals(DataType.VARCHAR, verified.getFunctions().get(fnName).getReturning().getDataType());
				assertNotNull(verified.getProcedures().get(spName));
				assertEquals(2, verified.getProcedures().get(spName).getArguments().size());
			} finally {
				try (Statement st = conn.createStatement()) {
					st.execute("DROP PROCEDURE IF EXISTS `" + dataset + "`.`" + spName + "`");
					st.execute("DROP FUNCTION IF EXISTS `" + dataset + "`.`" + fnName + "`");
					st.execute("DROP MATERIALIZED VIEW IF EXISTS `" + dataset + "`.`" + mvName + "`");
					st.execute("DROP VIEW IF EXISTS `" + dataset + "`.`" + viewDst + "`");
					st.execute("DROP VIEW IF EXISTS `" + dataset + "`.`" + viewSrc + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + partDst + "`");
					st.execute("DROP TABLE IF EXISTS `" + dataset + "`.`" + partSrc + "`");
				}
			}
		}
	}
}
