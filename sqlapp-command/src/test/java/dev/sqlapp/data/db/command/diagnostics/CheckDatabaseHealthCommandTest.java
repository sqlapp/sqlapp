/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.HealthRuleCoverage;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;
import dev.sqlapp.data.diagnostics.EvidenceMethod;
import dev.sqlapp.data.diagnostics.FailureKind;
import dev.sqlapp.data.diagnostics.RuleEvaluation;
import dev.sqlapp.data.diagnostics.RuleOutcome;
import dev.sqlapp.data.diagnostics.VerificationStatus;

class CheckDatabaseHealthCommandTest {

	@TempDir
	Path directory;

	private CheckDatabaseHealthCommand command() {
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:health");
		dataSource.setUser("sa");
		final CheckDatabaseHealthCommand command = new CheckDatabaseHealthCommand();
		command.setDataSource(dataSource);
		command.setReportFile(directory.resolve("health.json").toFile());
		return command;
	}

	private static HealthCheckCommandException fail(final CheckDatabaseHealthCommand command, final FailureKind kind) {
		final HealthCheckCommandException failure = assertThrows(HealthCheckCommandException.class, command::run);
		assertEquals(kind, failure.getFailureKind(), failure.getMessage());
		return failure;
	}

	@Test
	void unsupportedDatabaseFailsAfterWritingTheReports() throws Exception {
		final CheckDatabaseHealthCommand command = command();
		command.setMarkdownReportFile(directory.resolve("health.md").toFile());
		final HealthCheckCommandException failure = fail(command, FailureKind.POLICY_FAILED);
		assertTrue(failure.getMessage().contains("no rule could be checked"), failure.getMessage());
		assertEquals(HealthCheckRules.ALL.size(), failure.getResult().coverage().size());
		final String json = Files.readString(directory.resolve("health.json"));
		assertTrue(json.contains("UNSUPPORTED"));
		assertFalse(json.contains("jdbc:hsqldb"));
		assertTrue(Files.readString(directory.resolve("health.md")).contains("| HLT001 "));
	}

	@Test
	void configurationErrors() throws Exception {
		final CheckDatabaseHealthCommand noSource = new CheckDatabaseHealthCommand();
		fail(noSource, FailureKind.CONFIGURATION_ERROR);

		final CheckDatabaseHealthCommand thresholds = command();
		thresholds.setWarnAtPercent(BigDecimal.valueOf(90));
		fail(thresholds, FailureKind.CONFIGURATION_ERROR);
		assertTrue(Files.readString(directory.resolve("health.json")).contains("CONFIGURATION_ERROR"));

		final File policy = Files.writeString(directory.resolve("policy.yaml"), "failOnIndeterminate: false\n").toFile();
		final CheckDatabaseHealthCommand twice = command();
		twice.setPolicyFile(policy);
		twice.setFailOnIndeterminate(true);
		fail(twice, FailureKind.CONFIGURATION_ERROR);

		final CheckDatabaseHealthCommand overwrite = command();
		overwrite.setPolicyFile(policy);
		overwrite.setReportFile(policy);
		fail(overwrite, FailureKind.CONFIGURATION_ERROR);
		assertEquals("failOnIndeterminate: false\n", Files.readString(policy.toPath()), "the input is not overwritten");
	}

	@Test
	void policyFileKeepsTheDefaultOfThisCommand() throws Exception {
		final CheckDatabaseHealthCommand command = command();
		command.setPolicyFile(Files.writeString(directory.resolve("p.yaml"), "failOnSeverity: WARNING\n").toFile());
		final DiagnosticPolicy policy = fail(command, FailureKind.POLICY_FAILED).getResult().options().policy();
		assertTrue(policy.failOnIndeterminate());
		assertEquals("WARNING", policy.failOnSeverity().name());

		command.setPolicyFile(
				Files.writeString(directory.resolve("p2.yaml"), "failOnIndeterminate: false\n").toFile());
		assertFalse(fail(command, FailureKind.POLICY_FAILED).getResult().options().policy().failOnIndeterminate());
	}

	@Test
	void reportForms() {
		final DiagnosticTarget target = new DiagnosticTarget(null, "app", "SEQUENCE", null, "a|b");
		final DiagnosticTarget hidden = new DiagnosticTarget(null, null, "DATABASE", null, null);
		final DiagnosticFinding finding = new DiagnosticFinding("F1", "HLT002", "S1", target, DiagnosticSeverity.ERROR,
				DiagnosticSeverity.ERROR, EvidenceMethod.DATABASE_CATALOG, "90% used", "widen", null, false, List.of(),
				VerificationStatus.NOT_PERFORMED, null, Map.of("usedPercent", "90.00"));
		final HealthCheckResult result = new HealthCheckResult("PostgreSQL", "16", "db",
				List.of(new HealthRuleCoverage("HLT002", HealthRuleCoverage.Status.INCOMPLETE, 3, 1, List.of("pg_x"),
						"hidden")),
				Map.of("S1", target, "S2", hidden),
				List.of(new RuleEvaluation("HLT002", 1, "S2", RuleOutcome.INDETERMINATE,
						EvidenceMethod.DATABASE_CATALOG, List.of(), "rows can be hidden")),
				List.of(finding), List.of(), new HealthCheckOptions(List.of(), List.of(), List.of(),
						BigDecimal.valueOf(70), BigDecimal.valueOf(85), BigDecimal.valueOf(50), BigDecimal.valueOf(75),
						Duration.ofSeconds(5),
						HealthCheckOptions.DEFAULT_POLICY),
				new DiagnosticPolicy.PolicyEvaluation(false, List.of("1 finding")));
		final String json = HealthCheckReport.toJson(result, Instant.EPOCH);
		for (final String text : List.of("\"usedPercent\" : \"90.00\"", "\"excludedObjects\" : 1", "\"wraparoundWarnAtPercent\" : \"50\"", "rows can be hidden",
				"reportFingerprint")) {
			assertTrue(json.contains(text), json);
		}
		final String markdown = HealthCheckReport.toMarkdown(result);
		assertTrue(markdown.contains("DATABASE: rows can be hidden"), markdown);
		assertTrue(markdown.contains("To accept this state"), markdown);
		final String console = HealthCheckReport.toText(result);
		assertTrue(console.contains("ERROR HLT002 SEQUENCE app.a|b: 90% used"), console);
		assertTrue(console.contains("INDETERMINATE HLT002 DATABASE"), console);
	}
}
