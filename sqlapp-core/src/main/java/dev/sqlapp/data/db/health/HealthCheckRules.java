/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.List;

import dev.sqlapp.data.diagnostics.DiagnosticRule;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;

/**
 * The rules of the database health check. Rule IDs are never changed or reused;
 * an incompatible change of meaning gets a new ID.
 */
public final class HealthCheckRules {

	public static final String RULESET_ID = "sqlapp-health";

	public static final int RULESET_VERSION = 1;

	/** Usage at or above the warning threshold. */
	public static final DiagnosticRule SEQUENCE_USAGE_WARNING = rule("HLT001", DiagnosticSeverity.WARNING,
			"Sequence or identity column has used most of its values");

	/** Usage at or above the error threshold, or no value left. */
	public static final DiagnosticRule SEQUENCE_USAGE_ERROR = rule("HLT002", DiagnosticSeverity.ERROR,
			"Sequence or identity column is nearly or completely exhausted");

	/** Remainder of a failed concurrent index operation. */
	public static final DiagnosticRule INVALID_INDEX = rule("HLT003", DiagnosticSeverity.ERROR,
			"Index is invalid after an unfinished concurrent operation");

	/** Disabled index, which can be intended. */
	public static final DiagnosticRule DISABLED_INDEX = rule("HLT004", DiagnosticSeverity.WARNING,
			"Index is disabled");

	/** Partitioned index without an attached index for every partition. */
	public static final DiagnosticRule INCOMPLETE_PARTITIONED_INDEX = rule("HLT005", DiagnosticSeverity.INFO,
			"Index of a partitioned table is not complete for every partition");

	/** Age of the transaction IDs at or above the warning threshold. */
	public static final DiagnosticRule WRAPAROUND_WARNING = rule("HLT006", DiagnosticSeverity.WARNING,
			"Database is approaching transaction ID wraparound");

	/** Age of the transaction IDs at or above the error threshold. */
	public static final DiagnosticRule WRAPAROUND_ERROR = rule("HLT007", DiagnosticSeverity.ERROR,
			"Database is close to transaction ID wraparound");

	/** Existing rows can violate the constraint. */
	public static final DiagnosticRule CONSTRAINT_NOT_VALIDATED = rule("HLT008", DiagnosticSeverity.WARNING,
			"Constraint is not validated for the existing rows");

	/** Constraint without effect, which can be intended. */
	public static final DiagnosticRule CONSTRAINT_NOT_ENFORCED = rule("HLT009", DiagnosticSeverity.INFO,
			"Constraint is not enforced");

	public static final List<DiagnosticRule> ALL = List.of(SEQUENCE_USAGE_WARNING, SEQUENCE_USAGE_ERROR, INVALID_INDEX,
			DISABLED_INDEX, INCOMPLETE_PARTITIONED_INDEX, WRAPAROUND_WARNING, WRAPAROUND_ERROR,
			CONSTRAINT_NOT_VALIDATED, CONSTRAINT_NOT_ENFORCED);

	private HealthCheckRules() {
	}

	private static DiagnosticRule rule(final String id, final DiagnosticSeverity severity, final String title) {
		return new DiagnosticRule(id, 1, severity, title, false, List.of());
	}

	/** Returns the rule with the ID, or {@code null}. */
	public static DiagnosticRule get(final String id) {
		return ALL.stream().filter(rule -> rule.id().equals(id)).findFirst().orElse(null);
	}
}
