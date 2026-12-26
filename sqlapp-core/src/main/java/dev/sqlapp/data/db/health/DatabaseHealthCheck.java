/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy;
import dev.sqlapp.data.diagnostics.DiagnosticRule;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;
import dev.sqlapp.data.diagnostics.EvidenceMethod;
import dev.sqlapp.data.diagnostics.RuleEvaluation;
import dev.sqlapp.data.diagnostics.RuleOutcome;
import dev.sqlapp.data.diagnostics.VerificationStatus;

/**
 * Read-only preventive check of a live database: sequences and identity columns
 * that run out of values, and indexes that the database does not use. It reads
 * catalog views only, never table data, and changes nothing.
 *
 * <pre>
 * HealthCheckResult result = DatabaseHealthCheck.check(connection, dialect, HealthCheckOptions.DEFAULT);
 * </pre>
 *
 * See {@code docs/development/database-health-check-design.md}.
 */
public final class DatabaseHealthCheck {

	/** Code of a {@code schemas} pattern that matched no checked object. */
	public static final String UNMATCHED_SCHEMA = "CONFIG_UNMATCHED_SCHEMA";

	/** Code of an {@code excludeObjects} pattern that matched nothing. */
	public static final String UNUSED_EXCLUDE = "CONFIG_UNUSED_EXCLUDE";

	private static final List<DiagnosticRule> SEQUENCE_RULES = List.of(HealthCheckRules.SEQUENCE_USAGE_WARNING,
			HealthCheckRules.SEQUENCE_USAGE_ERROR);

	private static final List<DiagnosticRule> INDEX_RULES = List.of(HealthCheckRules.INVALID_INDEX,
			HealthCheckRules.DISABLED_INDEX, HealthCheckRules.INCOMPLETE_PARTITIONED_INDEX);

	private final HealthCheckOptions options;
	private final List<HealthRuleCoverage> coverage = new ArrayList<>();
	private final Map<String, DiagnosticTarget> subjects = new LinkedHashMap<>();
	private final List<RuleEvaluation> evaluations = new ArrayList<>();
	private final List<DiagnosticFinding> findings = new ArrayList<>();
	private final Map<String, Pattern> schemas;
	private final Map<String, Pattern> excludes;
	private final Set<String> usedPatterns = new HashSet<>();

	private DatabaseHealthCheck(final HealthCheckOptions options) {
		this.options = options;
		this.schemas = patterns(options.schemas());
		this.excludes = patterns(options.excludeObjects());
	}

	/**
	 * Checks the connected database.
	 *
	 * @param connection connection; neither committed nor closed
	 * @param dialect    dialect of the connection
	 * @param options    options
	 * @return the result
	 * @throws SQLException when the catalog cannot be read
	 */
	public static HealthCheckResult check(final Connection connection, final Dialect dialect,
			final HealthCheckOptions options) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		final String database = connection.getCatalog();
		return new DatabaseHealthCheck(options).run(connection, dialect.createHealthCatalogReader(),
				metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), database);
	}

	static HealthCheckResult check(final Connection connection, final HealthCatalogReader reader,
			final HealthCheckOptions options) throws SQLException {
		return new DatabaseHealthCheck(options).run(connection, reader, "test", "1", "db");
	}

	private HealthCheckResult run(final Connection connection, final HealthCatalogReader reader, final String product,
			final String version, final String database) throws SQLException {
		final Set<String> supported = reader == null ? Set.of() : reader.supportedRules();
		final List<DiagnosticRule> sequenceRules = active(SEQUENCE_RULES, supported);
		final List<DiagnosticRule> indexRules = active(INDEX_RULES, supported);
		final int timeout = options.timeoutSeconds();
		if (!sequenceRules.isEmpty()) {
			final CatalogRead<SequenceState> read = reader.readSequences(connection, timeout);
			final List<SequenceState> selected = select(read, SequenceState::target, sequenceRules);
			selected.forEach(state -> checkSequence(state, sequenceRules));
		}
		if (!indexRules.isEmpty()) {
			final CatalogRead<IndexState> read = reader.readIndexes(connection, timeout);
			final List<IndexState> selected = select(read, IndexState::target, indexRules);
			selected.forEach(state -> checkIndex(state, indexRules));
		}
		coverage.sort(java.util.Comparator.comparing(HealthRuleCoverage::ruleId));

		final DiagnosticPolicy.Application application = options.policy().apply(findings);
		final List<ConfigurationDiagnostic> diagnostics = new ArrayList<>(application.diagnostics());
		if (!sequenceRules.isEmpty() || !indexRules.isEmpty()) {
			unmatched(schemas, UNMATCHED_SCHEMA, DiagnosticSeverity.WARNING, "schemas entry matched no checked object: ",
					diagnostics);
			unmatched(excludes, UNUSED_EXCLUDE, DiagnosticSeverity.INFO, "excludeObjects entry matched nothing: ",
					diagnostics);
		}
		final int indeterminate = (int) evaluations.stream()
				.filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).count();
		final DiagnosticPolicy.PolicyEvaluation evaluated = options.policy().evaluate(application.findings(),
				indeterminate, diagnostics);
		return new HealthCheckResult(product, version, database, coverage, subjects, evaluations,
				application.findings(), diagnostics, options, withUnsupported(evaluated));
	}

	/**
	 * A rule named in the options that the database does not support, or a run
	 * without any supported rule, fails the policy: nothing was checked.
	 */
	private DiagnosticPolicy.PolicyEvaluation withUnsupported(final DiagnosticPolicy.PolicyEvaluation evaluated) {
		final List<String> unsupported = coverage.stream()
				.filter(item -> item.status() == HealthRuleCoverage.Status.UNSUPPORTED)
				.map(HealthRuleCoverage::ruleId).toList();
		final List<String> reasons = new ArrayList<>(evaluated.reasons());
		if (unsupported.size() == coverage.size()) {
			reasons.add("no rule could be checked: this database is not supported for "
					+ String.join(", ", unsupported));
		} else if (!options.rules().isEmpty() && !unsupported.isEmpty()) {
			reasons.add("requested rule(s) not supported for this database: " + String.join(", ", unsupported));
		}
		return new DiagnosticPolicy.PolicyEvaluation(reasons.isEmpty(), reasons);
	}

	/** The requested and supported rules; the unsupported ones are recorded. */
	private List<DiagnosticRule> active(final List<DiagnosticRule> rules, final Set<String> supported) {
		final List<DiagnosticRule> active = new ArrayList<>();
		for (final DiagnosticRule rule : rules) {
			if (!options.rules().isEmpty() && !options.rules().contains(rule.id())) {
				continue;
			}
			if (supported.contains(rule.id())) {
				active.add(rule);
			} else {
				coverage.add(new HealthRuleCoverage(rule.id(), HealthRuleCoverage.Status.UNSUPPORTED, 0, 0, List.of(),
						null));
			}
		}
		return active;
	}

	private <T> List<T> select(final CatalogRead<T> read, final Function<T, DiagnosticTarget> target,
			final List<DiagnosticRule> rules) {
		final List<T> selected = read.objects().stream().filter(object -> isSelected(target.apply(object))).toList();
		final int excluded = read.objects().size() - selected.size();
		String database = null;
		for (final DiagnosticRule rule : rules) {
			coverage.add(new HealthRuleCoverage(rule.id(),
					read.incompleteReason() == null ? HealthRuleCoverage.Status.CHECKED
							: HealthRuleCoverage.Status.INCOMPLETE,
					selected.size(), excluded, read.sources(), read.incompleteReason()));
			if (read.incompleteReason() != null) {
				if (database == null) {
					database = subject(new DiagnosticTarget(null, null, "DATABASE", null, null));
				}
				indeterminate(rule, database, read.incompleteReason());
			}
		}
		return selected;
	}

	// ------------------------------------------------------------------ scope

	private boolean isSelected(final DiagnosticTarget target) {
		boolean inSchema = schemas.isEmpty();
		for (final Map.Entry<String, Pattern> entry : schemas.entrySet()) {
			if (entry.getValue().matcher(target.schema() == null ? "" : target.schema()).matches()) {
				usedPatterns.add(entry.getKey());
				inSchema = true;
			}
		}
		if (!inSchema) {
			return false;
		}
		final String prefix = target.schema() == null ? "" : target.schema() + ".";
		final String owner = prefix + (target.parent() == null ? target.name() : target.parent());
		final String full = target.parent() == null ? owner : owner + "." + target.name();
		boolean excluded = false;
		for (final Map.Entry<String, Pattern> entry : excludes.entrySet()) {
			if (entry.getValue().matcher(owner).matches() || entry.getValue().matcher(full).matches()) {
				usedPatterns.add(entry.getKey());
				excluded = true;
			}
		}
		return !excluded;
	}

	/** Patterns with {@code *} for any text; every other character is literal. */
	private static Map<String, Pattern> patterns(final List<String> texts) {
		final Map<String, Pattern> patterns = new LinkedHashMap<>();
		for (final String text : texts) {
			final StringBuilder regex = new StringBuilder();
			for (final String part : text.split("\\*", -1)) {
				if (!regex.isEmpty()) {
					regex.append(".*");
				}
				regex.append(Pattern.quote(part));
			}
			patterns.put(text, Pattern.compile(regex.toString(), Pattern.DOTALL));
		}
		return patterns;
	}

	private void unmatched(final Map<String, Pattern> patterns, final String code, final DiagnosticSeverity severity,
			final String message, final List<ConfigurationDiagnostic> diagnostics) {
		for (final String pattern : patterns.keySet()) {
			if (!usedPatterns.contains(pattern)) {
				diagnostics.add(new ConfigurationDiagnostic(code, severity, message + pattern, null));
			}
		}
	}

	// ------------------------------------------------------------------ rules

	private void checkSequence(final SequenceState state, final List<DiagnosticRule> rules) {
		if (state.next() == null) {
			final String subject = subject(state.target());
			rules.forEach(rule -> indeterminate(rule, subject, state.unreadReason()));
			return;
		}
		final SequenceUsage usage = SequenceUsage.of(state);
		if (usage == null) {
			return;
		}
		// Only the more severe rule is reported. When only the warning is requested,
		// it covers the higher usage too.
		final DiagnosticRule rule;
		if (rules.contains(HealthCheckRules.SEQUENCE_USAGE_ERROR)
				&& (usage.exhausted() || usage.isAtLeast(options.errorAtPercent()))) {
			rule = HealthCheckRules.SEQUENCE_USAGE_ERROR;
		} else if (rules.contains(HealthCheckRules.SEQUENCE_USAGE_WARNING)
				&& (usage.exhausted() || usage.isAtLeast(options.warnAtPercent()))) {
			rule = HealthCheckRules.SEQUENCE_USAGE_WARNING;
		} else {
			return;
		}
		final Map<String, String> facts = new LinkedHashMap<>();
		facts.put("usedPercent", usage.percent().toPlainString());
		facts.put("nextValue", text(usage.next()));
		facts.put("limit", text(usage.limit()));
		facts.put("limitedBy", usage.limitedBy() == null ? state.identityColumn() ? "column type" : "sequence"
				: usage.limitedBy().displayName() + " " + usage.limitedBy().typeName());
		facts.put("remainingValues", usage.remaining().toString());
		facts.put("increment", text(state.increment()));
		facts.put("cycle", String.valueOf(state.cycle()));
		if (!state.columns().isEmpty()) {
			facts.put("columns", String.join(", ", state.columns().stream()
					.map(column -> column.displayName() + " " + column.typeName()).toList()));
		}
		final StringBuilder reason = new StringBuilder();
		if (usage.exhausted()) {
			reason.append("No value is left: the next value ").append(text(usage.next())).append(" is beyond the limit ")
					.append(text(usage.limit()));
		} else {
			reason.append(usage.percent().toPlainString()).append("% of the values are used; ")
					.append(usage.remaining()).append(" left before the limit ").append(text(usage.limit()));
		}
		if (usage.limitedBy() != null) {
			reason.append(" of column ").append(usage.limitedBy().displayName()).append(" (")
					.append(usage.limitedBy().typeName()).append(')');
		}
		reason.append('.');
		if (state.columns().isEmpty() && !state.identityColumn()) {
			reason.append(" No column that uses this sequence is known, so only the range of the sequence was checked.");
		}
		final String action = usage.limitedBy() != null || state.identityColumn()
				? "Plan a wider column type, together with the columns that refer to it, before inserts fail."
				: "Raise the maximum of the sequence, after checking that the columns it fills can hold the values.";
		risk(rule, state.target(), reason.toString(), action, facts);
	}

	private void checkIndex(final IndexState state, final List<DiagnosticRule> rules) {
		final String detail = state.detail() == null ? "" : " " + state.detail();
		switch (state.status()) {
		case USABLE -> {
			// counted in the coverage
		}
		case UNDECIDED -> {
			if (rules.contains(HealthCheckRules.INVALID_INDEX)) {
				indeterminate(HealthCheckRules.INVALID_INDEX, subject(state.target()),
						"The index is invalid, but an index operation may be running on its table." + detail);
			}
		}
		case INVALID -> risk(rules, HealthCheckRules.INVALID_INDEX, state,
				"The index is invalid and queries do not use it, while it can still slow down changes." + detail,
				"Find out why the concurrent operation failed, then drop the index and create it again, or rebuild it.");
		case DISABLED -> risk(rules, HealthCheckRules.DISABLED_INDEX, state,
				"The index is disabled and queries do not use it." + detail,
				"Rebuild the index to enable it, or drop it when it is no longer needed.");
		case INCOMPLETE_PARTITIONED -> risk(rules, HealthCheckRules.INCOMPLETE_PARTITIONED_INDEX, state,
				"Not every partition has an index attached to this index." + detail,
				"Create the missing indexes of the partitions and attach them.");
		}
	}

	private void risk(final List<DiagnosticRule> rules, final DiagnosticRule rule, final IndexState state,
			final String reason, final String action) {
		if (rules.contains(rule)) {
			risk(rule, state.target(), reason, action, Map.of("status", state.status().name()));
		}
	}

	private void risk(final DiagnosticRule rule, final DiagnosticTarget target, final String reason,
			final String action, final Map<String, String> facts) {
		final String subject = subject(target);
		final String id = "F" + (findings.size() + 1);
		findings.add(new DiagnosticFinding(id, rule.id(), subject, target, rule.defaultSeverity(),
				rule.defaultSeverity(), EvidenceMethod.DATABASE_CATALOG, reason, action, null, false, List.of(),
				VerificationStatus.NOT_PERFORMED, null, facts));
		evaluations.add(new RuleEvaluation(rule.id(), rule.version(), subject, RuleOutcome.RISK_DETECTED,
				EvidenceMethod.DATABASE_CATALOG, List.of(id), null));
	}

	private void indeterminate(final DiagnosticRule rule, final String subject, final String note) {
		evaluations.add(new RuleEvaluation(rule.id(), rule.version(), subject, RuleOutcome.INDETERMINATE,
				EvidenceMethod.DATABASE_CATALOG, List.of(), note));
	}

	private String subject(final DiagnosticTarget target) {
		final String id = "S" + (subjects.size() + 1);
		subjects.put(id, target);
		return id;
	}

	private static String text(final BigDecimal value) {
		return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
	}
}
