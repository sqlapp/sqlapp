/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import dev.sqlapp.data.db.command.diagnostics.CheckSchemaDriftCommand;
import dev.sqlapp.data.db.command.diagnostics.DdlRiskCommandException;
import dev.sqlapp.data.db.command.diagnostics.DdlRiskReport;
import dev.sqlapp.data.db.command.diagnostics.DiagnoseDdlRiskCommand;
import dev.sqlapp.data.db.command.diagnostics.SchemaDriftCommandException;
import dev.sqlapp.data.db.command.diagnostics.SchemaDriftReport;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.RuleOutcome;
import dev.sqlapp.data.schemas.diagnostics.DdlRiskResult;
import dev.sqlapp.data.schemas.diagnostics.OutOfScopeReason;
import dev.sqlapp.data.schemas.diagnostics.SchemaDriftResult;

/** Runs the risk and drift commands with their default policy. */
final class SchemaCheckService {
	/**
	 * Reads files only.
	 *
	 * @param renames rename declarations, or {@code null}
	 */
	SchemaCheck risk(final Path before, final Path after, final Path renames) {
		final var command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(before.toFile());
		command.setAfterSchemaFile(after.toFile());
		if (renames != null) {
			command.setRenameDetection("EXPLICIT");
			command.setRenamesFile(renames.toFile());
		}
		try {
			command.run();
			return risk(command.getResult());
		} catch (final DdlRiskCommandException e) {
			// A failed policy is a completed check that carries its result.
			return e.getResult() == null ? SchemaCheck.failed(EditorStatusPanel.failureDetails(e))
					: risk(e.getResult());
		} catch (final RuntimeException e) {
			return SchemaCheck.failed(EditorStatusPanel.failureDetails(e));
		}
	}

	private static SchemaCheck risk(final DdlRiskResult result) {
		final var summary = result.summary();
		return SchemaCheck.completed(summary.findings() - summary.suppressedFindings(),
				summary.outcomes().getOrDefault(RuleOutcome.INDETERMINATE, 0)
						+ unchecked(summary.outOfScopeByReason()),
				!result.policyPassed(), DdlRiskReport.toText(result) + actions(result.findings()));
	}

	/**
	 * Compares a database with a Schema XML file. Only metadata is read. The
	 * history tables of the migration are not differences.
	 */
	SchemaCheck drift(final Path baseline, final PlanningJdbc.Spec connection, final char[] password,
			final String historyTable) {
		Path folder = null;
		try {
			folder = Files.createTempDirectory("sqlapp-drift-");
			final Path actual = folder.resolve("actual.xml");
			new SchemaExportService().export(connection, password, List.of(baseline), historyTable, actual);
			final var command = new CheckSchemaDriftCommand();
			command.setExpectedSchemaFile(baseline.toFile());
			command.setActualSchemaFile(actual.toFile());
			try {
				command.run();
				return drift(command.getResult());
			} catch (final SchemaDriftCommandException e) {
				return e.getResult() == null ? SchemaCheck.failed(EditorStatusPanel.failureDetails(e))
						: drift(e.getResult());
			}
		} catch (final IOException | RuntimeException e) {
			return SchemaCheck.failed(
					SecretRedaction.redact(EditorStatusPanel.failureDetails(e), connection, password));
		} finally {
			Arrays.fill(password, '\0');
			delete(folder);
		}
	}

	private static SchemaCheck drift(final SchemaDriftResult result) {
		final var summary = result.summary();
		return SchemaCheck.completed(summary.findings() - summary.suppressedFindings(),
				summary.outcomes().getOrDefault(RuleOutcome.INDETERMINATE, 0)
						+ unchecked(summary.outOfScopeByReason()),
				!result.policyPassed(), SchemaDriftReport.toText(result) + actions(result.findings()));
	}

	/** Changes for which a rule is missing; a new table, for example, needs none. */
	private static int unchecked(final java.util.Map<OutOfScopeReason, Integer> reasons) {
		return reasons.getOrDefault(OutOfScopeReason.RULE_NOT_IMPLEMENTED, 0)
				+ reasons.getOrDefault(OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE, 0);
	}

	private static String actions(final List<DiagnosticFinding> findings) {
		final var text = new StringBuilder();
		for (final DiagnosticFinding finding : findings)
			text.append("\n").append(finding.ruleId()).append(' ').append(finding.target().displayName()).append(": ")
					.append(finding.action());
		return text.isEmpty() ? "" : "\nRecommended actions:" + text + "\n";
	}

	private static void delete(final Path folder) {
		if (folder == null)
			return;
		try {
			Files.deleteIfExists(folder.resolve("actual.xml"));
			Files.deleteIfExists(folder);
		} catch (final IOException e) {
			folder.toFile().deleteOnExit();
		}
	}
}
