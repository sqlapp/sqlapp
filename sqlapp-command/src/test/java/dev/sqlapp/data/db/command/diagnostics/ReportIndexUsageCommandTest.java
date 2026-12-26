/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

class ReportIndexUsageCommandTest {

	private static String message(final ReportIndexUsageCommand command) {
		Throwable failure = assertThrows(RuntimeException.class, command::run);
		final StringBuilder text = new StringBuilder();
		for (; failure != null; failure = failure.getCause()) {
			text.append(failure.getMessage()).append('\n');
		}
		return text.toString();
	}

	private static ReportIndexUsageCommand command() {
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:indexusage");
		dataSource.setUser("sa");
		final ReportIndexUsageCommand command = new ReportIndexUsageCommand();
		command.setDataSource(dataSource);
		return command;
	}

	@Test
	void invalidRuns() {
		assertThrows(CommandException.class, () -> new ReportIndexUsageCommand().run());
		assertTrue(message(command()).contains("not supported for dialect"));
		final ReportIndexUsageCommand period = command();
		period.setMinObservationPeriod(Duration.ofDays(-1));
		assertTrue(message(period).contains("minObservationPeriod"));
		final ReportIndexUsageCommand sameFile = command();
		sameFile.setReportFile(new File("same"));
		sameFile.setMarkdownReportFile(new File("same"));
		assertTrue(message(sameFile).contains("must differ"));
	}

	private static IndexInfo index(final String name, final long size, final long reads, final String... keys) {
		return new IndexInfo(new DiagnosticTarget(null, "app", "INDEX", "a|b", name), "btree", true, true,
				List.of(keys).stream().map(key -> new Key(key, key)).toList(), List.of(), null, null, Role.NONE, true,
				size, reads, 7L, null, null);
	}

	@Test
	void reportForms() {
		final Instant now = Instant.parse("2026-12-26T00:00:00Z");
		final IndexUsageRead read = new IndexUsageRead(
				List.of(index("short", 1536, 3, "x"), index("long", 8192, 4, "x", "y"), index("idle", 10, 0, "z")),
				List.of(), false, now, now.minus(Duration.ofDays(1)), null, true, "rows can be hidden", List.of("pg_x"),
				List.of("a note"));
		final IndexUsageReport report = IndexUsageAnalysis.analyze(read, IndexUsageOptions.DEFAULT, "PostgreSQL", "16",
				"db");
		final String json = IndexUsageReportWriter.toJson(report, Instant.EPOCH);
		for (final String text : List.of("sqlapp.index-usage-report", "\"REDUNDANT\" : 1", "TABLE_ROWS",
				"rows can be hidden", "\"undecided\" : 1", "btree (x, y)", "reportFingerprint")) {
			assertTrue(json.contains(text), text + json);
		}
		final String markdown = IndexUsageReportWriter.toMarkdown(report);
		assertTrue(markdown.contains("| REDUNDANT | long: btree (x, y) |"), markdown);
		assertTrue(markdown.contains("a\\|b"), markdown);
		assertTrue(markdown.contains("## Without a read, but not observed long enough"), markdown);
		final String console = IndexUsageReportWriter.toText(report);
		assertTrue(console.contains("REDUNDANT INDEX app.a|b.short (1.5 KiB, reads 3), covered by long"), console);
		assertTrue(console.contains("unused indexes were not decided"), console);
		for (final String text : List.of(json, markdown, console)) {
			assertFalse(text.toUpperCase(java.util.Locale.ROOT).contains("DROP INDEX"), text);
		}
	}

	@Test
	void sizes() {
		assertEquals("0 B", IndexUsageReportWriter.size(0L));
		assertEquals("100 B", IndexUsageReportWriter.size(100L));
		assertEquals("10 MiB", IndexUsageReportWriter.size(10L << 20));
		assertEquals("2048 TiB", IndexUsageReportWriter.size(1L << 51));
	}
}
