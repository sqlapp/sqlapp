/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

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
