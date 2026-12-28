/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparison;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ReportSlowQueriesCommandTest {

	@TempDir
	Path tempDir;

	@Test
	void writesJsonAndHtmlWithNullsEscapingAndNoLiterals() throws Exception {
		Instant now = Instant.parse("2026-12-26T10:00:00Z");
		SqlLiteralMasker.Result masked = SqlLiteralMasker.mask(
				"SELECT \"<script>alert(1)</script>\" FROM users WHERE email = 'SECRET_EMAIL_987' AND pin = 445566 -- SECRET_COMMENT",
				SqlLiteralMasker.Options.POSTGRES);
		assertTrue(masked.maskable());

		SlowQueryStatement stmt1 = new SlowQueryStatement("1001", null, true, 12, 240.0, 20.0, 50.0, null, null, 1200L,
				100.0, null, null, null, null, now.minusSeconds(3600), StatementTextStatus.SHOWN, masked.maskedText(),
				masked.fingerprint());
		SlowQueryStatement stmt2 = new SlowQueryStatement("1002", new SlowQueryModule("dbo", "<bad&mod>", null), null,
				3, 90.0, 30.0, 40.0, 30.0, 10.0, 300L, 100.0, 1L, 0L, 2, 1, null, StatementTextStatus.NOT_MASKABLE,
				null, null);

		SlowQueryReport report = new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "PostgreSQL", "17.2",
				new DatabaseIdentity("sys-1", "16384", "appdb"), now, SlowQuerySource.PG_STAT_STATEMENTS,
				Map.of("extensionVersion", "1.11", "extensionSchema", "public", "track", "top"),
				SlowQueryAggregation.CUMULATIVE, null, now, 8192, false,
				List.of("Incomplete due to <untrusted> & 'reason'"), false, 2, 330.0,
				new HiddenStatementsSummary(2, 50.0, 50.0 / 330.0), List.of(stmt1, stmt2));

		Path jsonPath = tempDir.resolve("out/report.json");
		Path htmlPath = tempDir.resolve("out/report.html");
		SlowQueryReportJsonWriter.write(report, jsonPath.toFile());
		SlowQueryReportHtmlWriter.write(report, htmlPath.toFile(), 20);

		String json = Files.readString(jsonPath, StandardCharsets.UTF_8);
		String html = Files.readString(htmlPath, StandardCharsets.UTF_8);
		ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
		String console = cmd.formatSummary(report);

		// Nulls remain JSON null, never 0
		JsonNode root = JsonMapper.builder().build().readTree(json);
		assertTrue(root.get("periodStart").isNull());
		JsonNode first = root.get("statements").get(0);
		assertTrue(first.get("totalCpuTimeMs").isNull());
		assertTrue(first.get("abortedExecutions").isNull());
		assertEquals("SHOWN", first.get("textStatus").asString());
		assertEquals("NOT_MASKABLE", root.get("statements").get(1).get("textStatus").asString());

		// HTML shows "not available" for nulls, "unknown" for null periodStart, and escapes HTML
		assertTrue(html.contains("not available"));
		assertTrue(html.contains("unknown"));
		assertTrue(html.contains("Incomplete report"));
		assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
		assertFalse(html.contains("<script>"));
		assertTrue(html.contains("&lt;bad&amp;mod&gt;"));
		assertTrue(html.contains("Top Statements by Total Time"));
		assertTrue(html.contains("Top Statements by Mean Time"));
		assertTrue(html.contains("Top Statements by Logical Reads"));

		// Prepared secrets never appear in JSON, HTML or console summary
		for (String secret : List.of("SECRET_EMAIL_987", "445566", "SECRET_COMMENT")) {
			assertFalse(json.contains(secret), "secret in JSON: " + secret);
			assertFalse(html.contains(secret), "secret in HTML: " + secret);
			assertFalse(console.contains(secret), "secret in console: " + secret);
		}
	}

	@Test
	void failsWhenNoOutputFileIsConfigured() {
		ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
		assertThrows(CommandException.class, cmd::run);
	}

	@Test
	void roundTripsJsonAndRendersComparisonSection() throws Exception {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T12:00:00Z");

		SqlLiteralMasker.Result masked = SqlLiteralMasker.mask("SELECT * FROM orders WHERE email = 'SECRET_CMP_123'",
				SqlLiteralMasker.Options.POSTGRES);
		SlowQueryStatement baseStmt = new SlowQueryStatement("100", null, true, 20, 2000.0, 100.0, 120.0, null, null,
				400L, 20.0, null, null, null, null, t0, StatementTextStatus.SHOWN, masked.maskedText(),
				masked.fingerprint());
		SlowQueryReport baseline = new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "PostgreSQL", "17.2",
				new DatabaseIdentity("sys-1", "16384", "app"), t1, SlowQuerySource.PG_STAT_STATEMENTS,
				Map.of("extensionVersion", "1.11", "dealloc", 0L), SlowQueryAggregation.CUMULATIVE, t0, t1, 8192, true,
				List.of(), false, 1, 2000.0, null, List.of(baseStmt));

		Path baseFile = tempDir.resolve("baseline.json");
		SlowQueryReportJsonWriter.write(baseline, baseFile.toFile());
		SlowQueryReport loaded = SlowQueryReportJsonReader.read(baseFile.toFile());
		assertEquals(baseline.databaseProduct(), loaded.databaseProduct());
		assertEquals(baseline.databaseIdentity(), loaded.databaseIdentity());
		assertEquals(1, loaded.statements().size());
		assertEquals("100", loaded.statements().getFirst().identifier());

		SlowQueryStatement curStmt = new SlowQueryStatement("100", null, true, 40, 6000.0, 150.0, 300.0, null, null,
				1000L, 25.0, null, null, null, null, t0, StatementTextStatus.SHOWN, masked.maskedText(),
				masked.fingerprint());
		SlowQueryReport current = new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "PostgreSQL", "17.2",
				new DatabaseIdentity("sys-1", "16384", "app"), t2, SlowQuerySource.PG_STAT_STATEMENTS,
				Map.of("extensionVersion", "1.11", "dealloc", 0L), SlowQueryAggregation.CUMULATIVE, t0, t2, 8192, true,
				List.of(), false, 1, 6000.0, null, List.of(curStmt));

		SlowQueryComparison comp = SlowQueryComparator.compare(loaded, current, SlowQueryComparisonOptions.defaults());
		assertEquals(1, comp.regressionCount());

		Path curJson = tempDir.resolve("current.json");
		Path curHtml = tempDir.resolve("current.html");
		SlowQueryReportJsonWriter.write(current, comp, null, curJson.toFile());
		SlowQueryReportHtmlWriter.write(current, comp, null, curHtml.toFile(), 20);

		String json = Files.readString(curJson, StandardCharsets.UTF_8);
		String html = Files.readString(curHtml, StandardCharsets.UTF_8);
		JsonNode root = JsonMapper.builder().build().readTree(json);
		assertEquals(1, root.path("comparison").path("regressionCount").asInt());
		assertEquals("REGRESSION", root.path("comparison").path("statements").get(0).path("status").asString());
		assertTrue(html.contains("Comparison against Baseline"));
		assertTrue(html.contains("REGRESSION"));
		assertFalse(json.contains("SECRET_CMP_123"));
		assertFalse(html.contains("SECRET_CMP_123"));

		// Unsupported format version is rejected
		assertThrows(CommandException.class, () -> SlowQueryReportJsonReader.read("{\"formatVersion\":99}"));
	}

	@Test
	void rejectsFailOnRegressionWithoutBaseline() {
		ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
		cmd.setReportFile(tempDir.resolve("out.json").toFile());
		cmd.setFailOnRegression(true);
		CommandException ex = assertThrows(CommandException.class, cmd::run);
		assertTrue(ex.getMessage().contains("baselineReportFile"));
	}

	@Test
	void failsOnRegressionOnlyAfterWritingReports() throws Exception {
		Path baseline = tempDir.resolve("baseline.json");
		SlowQueryReportJsonWriter.write(cumulativeReport("2026-12-26T00:00:00Z", 20, 2000.0), baseline.toFile());
		// 20 more executions with 4000 ms: 100 ms -> 200 ms
		SlowQueryReport slower = cumulativeReport("2026-12-26T12:00:00Z", 40, 6000.0);

		Path json = tempDir.resolve("current.json");
		Path html = tempDir.resolve("current.html");
		ReportSlowQueriesCommand failing = commandReturning(slower);
		failing.setBaselineReportFile(baseline.toFile());
		failing.setReportFile(json.toFile());
		failing.setHtmlReportFile(html.toFile());
		failing.setFailOnRegression(true);
		CommandException ex = assertThrows(CommandException.class, failing::run);
		assertTrue(ex.getMessage().contains("regressions detected: 1"), ex.getMessage());
		assertEquals(1, JsonMapper.builder().build().readTree(Files.readString(json, StandardCharsets.UTF_8))
				.path("comparison").path("regressionCount").asInt());
		assertTrue(Files.readString(html, StandardCharsets.UTF_8).contains("REGRESSION"));

		// The same regression only reports by default
		ReportSlowQueriesCommand reporting = commandReturning(slower);
		reporting.setBaselineReportFile(baseline.toFile());
		reporting.setReportFile(json.toFile());
		reporting.run();
		assertEquals(1, reporting.getComparison().regressionCount());

		// No regression passes
		ReportSlowQueriesCommand passing = commandReturning(cumulativeReport("2026-12-26T12:00:00Z", 40, 4000.0));
		passing.setBaselineReportFile(baseline.toFile());
		passing.setReportFile(json.toFile());
		passing.setFailOnRegression(true);
		passing.run();
		assertEquals(0, passing.getComparison().regressionCount());
	}

	@Test
	void rejectsOutputThatWouldOverwriteTheBaseline() throws Exception {
		Path baseline = tempDir.resolve("baseline.json");
		SlowQueryReportJsonWriter.write(cumulativeReport("2026-12-26T00:00:00Z", 20, 2000.0), baseline.toFile());
		String before = Files.readString(baseline, StandardCharsets.UTF_8);
		Files.createDirectories(tempDir.resolve("sub"));
		Path sameFile = tempDir.resolve("sub").resolve("..").resolve("baseline.json");

		ReportSlowQueriesCommand json = commandReturning(cumulativeReport("2026-12-26T12:00:00Z", 40, 6000.0));
		json.setBaselineReportFile(baseline.toFile());
		json.setReportFile(sameFile.toFile());
		CommandException jsonEx = assertThrows(CommandException.class, json::run);
		assertTrue(jsonEx.getMessage().startsWith("reportFile must not be the same file"), jsonEx.getMessage());

		ReportSlowQueriesCommand html = commandReturning(cumulativeReport("2026-12-26T12:00:00Z", 40, 6000.0));
		html.setBaselineReportFile(baseline.toFile());
		html.setHtmlReportFile(sameFile.toFile());
		CommandException htmlEx = assertThrows(CommandException.class, html::run);
		assertTrue(htmlEx.getMessage().startsWith("htmlReportFile must not be the same file"), htmlEx.getMessage());

		assertEquals(before, Files.readString(baseline, StandardCharsets.UTF_8));
	}

	@Test
	void showsTheTablesOfTheSchemaFile() throws Exception {
		Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT));
		orders.getColumns().add(new Column("<note>").setDataType(DataType.INT));
		orders.setPrimaryKey("pk_orders", orders.getColumns().get("id"));
		orders.getIndexes().add("ix_note", orders.getColumns().get("<note>"));
		Statistics.ROWS.setValue(orders, 1234567L);
		Catalog catalog = new Catalog("app");
		catalog.getSchemas().add(new Schema("public"));
		catalog.getSchemas().get("public").getTables().add(orders);
		View recent = new View("recent");
		recent.setStatement("SELECT o.id FROM orders o JOIN \"<lost>\" l ON l.id = o.id");
		catalog.getSchemas().get("public").getViews().add(recent);
		catalog.getSchemas().get("public").getViews().add(new View("opaque"));
		catalog.getSchemas().get("public").getSynonyms().add(new Synonym("ord").setObjectSchemaName("public").setObjectName("orders"));
		catalog.getSchemas().get("public").getSynonyms().add(new Synonym("far").setObjectSchemaName("hr").setObjectName("<pay>"));
		Path schemaFile = tempDir.resolve("schema.xml");
		catalog.writeXml(schemaFile.toFile());

		ReportSlowQueriesCommand command = commandReturning(
				cumulativeReport("2026-12-26T00:00:00Z", 20, 2000.0, "SELECT * FROM orders o JOIN tmp t ON o.id = t.id"));
		Path json = tempDir.resolve("tables.json");
		Path html = tempDir.resolve("tables.html");
		command.setSchemaFile(schemaFile.toFile());
		command.setReportFile(json.toFile());
		command.setHtmlReportFile(html.toFile());
		command.run();

		JsonNode root = JsonMapper.builder().build().readTree(Files.readString(json, StandardCharsets.UTF_8));
		JsonNode statement = root.get("statements").get(0);
		assertEquals("public.orders", statement.get("tables").get(0).asString());
		assertEquals("tmp", statement.get("tablesNotFound").get(0).asString());
		JsonNode table = root.get("tables").get(0);
		assertEquals("public.orders", table.get("name").asString());
		assertEquals(1234567L, table.get("rows").asLong());
		assertEquals("id", table.get("primaryKey").get(0).asString());
		assertEquals("ix_note", table.get("indexes").get(0).get("name").asString());
		String text = Files.readString(html, StandardCharsets.UTF_8);
		assertTrue(text.contains("<a href=\"#table-1\">public.orders</a> (1,234,567)"), text);
		assertTrue(text.contains("tmp: not in the schema file"));
		assertTrue(text.contains("<tr id=\"table-1\"><td>public.orders</td>"));
		assertTrue(text.contains("ix_note (&lt;note&gt;)"));

		command = commandReturning(cumulativeReport("2026-12-26T00:00:00Z", 20, 2000.0, "SELECT * FROM recent, opaque, ord, far"));
		command.setSchemaFile(schemaFile.toFile());
		command.setReportFile(json.toFile());
		command.setHtmlReportFile(html.toFile());
		command.run();
		root = JsonMapper.builder().build().readTree(Files.readString(json, StandardCharsets.UTF_8));
		assertEquals("public.orders", root.get("statements").get(0).get("tableSynonyms").get("ord").asString());
		assertEquals("public.recent", root.get("tables").get(0).get("name").asString());
		assertEquals("public.orders", root.get("tables").get(0).get("baseTables").get(0).asString());
		assertEquals("<lost>", root.get("tables").get(0).get("baseTablesNotFound").get(0).asString());
		text = Files.readString(html, StandardCharsets.UTF_8);
		assertTrue(text.contains("public.recent</a>, view of <a href=\"#table-2\">public.orders</a> (1,234,567)<br>"), text);
		assertTrue(text.contains("&lt;lost&gt; in this view: not found"));
		assertTrue(text.contains("view without a readable definition"));
		assertTrue(text.contains("public.orders</a> (1,234,567), synonym ord"));
		assertTrue(text.contains("far (synonym of hr.&lt;pay&gt;): not in the schema file"));
		assertTrue(text.contains("<tr id=\"table-2\"><td>public.orders</td>"));
		// Still a baseline for later comparisons
		assertEquals(1, SlowQueryReportJsonReader.read(json.toFile()).statements().size());

		// Without the file nothing is added
		command.setSchemaFile(null);
		command.run();
		assertFalse(Files.readString(json, StandardCharsets.UTF_8).contains("\"tables\""));
		assertFalse(Files.readString(html, StandardCharsets.UTF_8).contains("Tables (rows)"));

		command.setSchemaFile(schemaFile.toFile());
		command.setStatementText(StatementTextMode.NONE);
		assertTrue(assertThrows(CommandException.class, command::run).getMessage().contains("statementText=MASKED"));
		command.setStatementText(StatementTextMode.MASKED);
		command.setSchemaFile(tempDir.resolve("missing.xml").toFile());
		assertTrue(assertThrows(CommandException.class, command::run).getMessage().startsWith("schemaFile cannot be read"));
	}

	private static SlowQueryReport cumulativeReport(String reportedAt, long executions, double totalTimeMs) {
		return cumulativeReport(reportedAt, executions, totalTimeMs, "SELECT ?");
	}

	private static SlowQueryReport cumulativeReport(String reportedAt, long executions, double totalTimeMs,
			String text) {
		Instant reset = Instant.parse("2026-12-25T00:00:00Z");
		Instant end = Instant.parse(reportedAt);
		SlowQueryStatement stmt = new SlowQueryStatement("100", null, true, executions, totalTimeMs,
				totalTimeMs / executions, 300.0, null, null, executions * 10, 10.0, null, null, null, null, reset,
				StatementTextStatus.SHOWN, text, "fp-100");
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "PostgreSQL", "17.2",
				new DatabaseIdentity("sys-1", "16384", "app"), end, SlowQuerySource.PG_STAT_STATEMENTS,
				Map.of("extensionVersion", "1.11", "dealloc", 0L), SlowQueryAggregation.CUMULATIVE, reset, end, 8192,
				true, List.of(), false, 1, totalTimeMs, null, List.of(stmt));
	}

	/** A command whose dialect returns {@code report} instead of reading a database. */
	private static ReportSlowQueriesCommand commandReturning(SlowQueryReport report) {
		org.h2.jdbcx.JdbcDataSource ds = new org.h2.jdbcx.JdbcDataSource();
		ds.setURL("jdbc:h2:mem:slow_query_stub");
		ds.setUser("sa");
		ds.setPassword("");
		Dialect dialect = new H2(() -> null) {
			private static final long serialVersionUID = 1L;

			@Override
			public SlowQueryReader createSlowQueryReader() {
				return (connection, options) -> report;
			}
		};
		ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand() {
			@Override
			public Dialect getDialect(Connection connection) {
				return dialect;
			}
		};
		cmd.setDataSource(ds);
		return cmd;
	}

	@Test
	void failsOnUnsupportedDialectWithoutWritingEmptyReport() throws Exception {
		org.h2.jdbcx.JdbcDataSource ds = new org.h2.jdbcx.JdbcDataSource();
		ds.setURL("jdbc:h2:mem:slow_query_unsupported;DB_CLOSE_DELAY=-1");
		ds.setUser("sa");
		ds.setPassword("");

		Path jsonPath = tempDir.resolve("unsupported.json");
		ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
		cmd.setDataSource(ds);
		cmd.setReportFile(jsonPath.toFile());

		CommandException ex = assertThrows(CommandException.class, cmd::run);
		assertTrue(ex.getMessage().contains("not supported"));
		assertFalse(Files.exists(jsonPath), "must not create an empty report on unsupported dialect");
	}
}
