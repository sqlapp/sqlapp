/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.DiagnosticPolicy;
import dev.sqlapp.data.diagnostics.DiagnosticSeverity;
import dev.sqlapp.data.diagnostics.DiagnosticSuppression;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;
import dev.sqlapp.data.diagnostics.EvidenceMethod;
import dev.sqlapp.data.diagnostics.SeverityThreshold;

class DatabaseHealthCheckTest {

	private static final class Reader implements HealthCatalogReader {
		private final List<SequenceState> sequences = new ArrayList<>();
		private final List<IndexState> indexes = new ArrayList<>();
		private final List<WraparoundState> databases = new ArrayList<>();
		private final List<ConstraintState> constraints = new ArrayList<>();
		private Set<String> supported = Set.of("HLT001", "HLT002", "HLT003", "HLT005", "HLT006", "HLT007",
				"HLT008", "HLT009");
		private String incomplete;
		private Set<String> complete = Set.of();

		@Override
		public Set<String> supportedRules() {
			return supported;
		}

		@Override
		public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds) {
			return new CatalogRead<>(sequences, List.of("sequences"), incomplete, complete);
		}

		@Override
		public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds) {
			return new CatalogRead<>(indexes, List.of("indexes"), incomplete);
		}

		@Override
		public CatalogRead<WraparoundState> readWraparound(final Connection connection, final int timeoutSeconds) {
			return new CatalogRead<>(databases, List.of("databases"), incomplete);
		}

		@Override
		public CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds) {
			return new CatalogRead<>(constraints, List.of("constraints"), incomplete);
		}

		private Reader constraint(final String name, final ConstraintState.Status status) {
			constraints.add(new ConstraintState(new DiagnosticTarget(null, "app", "CONSTRAINT", "t", name), "check",
					status, "Validate it."));
			return this;
		}

		private Reader database(final String name, final long transactionAge, final long multixactAge) {
			databases.add(new WraparoundState(new DiagnosticTarget(null, null, "DATABASE", null, name),
					List.of(new WraparoundState.Counter("transaction IDs", "transactionId", transactionAge, 1000, 200),
							new WraparoundState.Counter("multixact IDs", "multixactId", multixactAge, 1000, 400)),
					"Oldest tables: t."));
			return this;
		}

		private Reader sequence(final String schema, final String name, final Integer next) {
			sequences.add(new SequenceState(new DiagnosticTarget(null, schema, "SEQUENCE", null, name), BigDecimal.ONE,
					BigDecimal.ONE, BigDecimal.valueOf(100), BigDecimal.ONE, false,
					next == null ? null : BigDecimal.valueOf(next), next == null ? "no privilege" : null, List.of(),
					false));
			return this;
		}

		private Reader index(final String table, final String name, final IndexState.Status status) {
			indexes.add(new IndexState(new DiagnosticTarget(null, "app", "INDEX", table, name), status, null));
			return this;
		}
	}

	private static HealthCheckOptions options(final List<String> rules, final List<String> schemas,
			final List<String> excludes, final DiagnosticPolicy policy) {
		return new HealthCheckOptions(rules, schemas, excludes, BigDecimal.valueOf(70), BigDecimal.valueOf(85),
				BigDecimal.valueOf(50), BigDecimal.valueOf(75), Duration.ofSeconds(1), policy);
	}

	private static HealthCheckResult check(final Reader reader, final HealthCheckOptions options) throws Exception {
		return DatabaseHealthCheck.check(null, reader, options);
	}

	private static List<String> ids(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " " + finding.target().name()).toList();
	}

	private static HealthRuleCoverage coverage(final HealthCheckResult result, final String ruleId) {
		return result.coverage().stream().filter(item -> ruleId.equals(item.ruleId())).findFirst().orElseThrow();
	}

	@Test
	void hiddenSchemasMatterOnlyWhenTheyAreChecked() throws Exception {
		final Reader reader = new Reader().sequence("app", "gone", 101);
		reader.supported = Set.of("HLT001", "HLT002");
		reader.incomplete = "hidden";
		reader.complete = Set.of("app");
		for (final List<String> schemas : List.of(List.<String>of(), List.of("a*"), List.of("app", "other"))) {
			final HealthCheckResult result = check(reader,
					options(List.of(), schemas, List.of(), HealthCheckOptions.DEFAULT_POLICY));
			assertEquals(2, result.indeterminate().size(), schemas.toString());
			assertEquals(HealthRuleCoverage.Status.INCOMPLETE, coverage(result, "HLT002").status());
		}
		final HealthCheckResult result = check(reader,
				options(List.of(), List.of("app"), List.of(), HealthCheckOptions.DEFAULT_POLICY));
		assertTrue(result.indeterminate().isEmpty());
		assertEquals(HealthRuleCoverage.Status.CHECKED, coverage(result, "HLT002").status());
		assertEquals(List.of("HLT002 gone"), ids(result));
	}

	@Test
	void tableWithUnreadableIndexesIsIndeterminateForEveryIndexRule() throws Exception {
		final Reader reader = new Reader();
		reader.indexes.add(new IndexState(new DiagnosticTarget(null, "app", "TABLE", null, "t"),
				IndexState.Status.UNREADABLE, "Denied."));
		final HealthCheckResult result = check(reader, HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT003", "HLT005"),
				result.indeterminate().stream().map(evaluation -> evaluation.ruleId()).sorted().toList());
	}

	@Test
	void actionOfTheDatabaseReplacesTheGeneralOne() throws Exception {
		final Reader reader = new Reader().index("t", "general", IndexState.Status.INVALID);
		reader.indexes.add(new IndexState(new DiagnosticTarget(null, "app", "INDEX", "t", "own"),
				IndexState.Status.INVALID, "Moved.", "Rebuild it."));
		final List<DiagnosticFinding> findings = check(reader, HealthCheckOptions.DEFAULT).findings();
		assertTrue(findings.get(0).action().contains("concurrent"), findings.get(0).action());
		assertEquals("Rebuild it.", findings.get(1).action());
		assertTrue(findings.get(1).reason().endsWith(" Moved."), findings.get(1).reason());
	}

	@Test
	void constraints() throws Exception {
		final Reader reader = new Reader().constraint("ok", ConstraintState.Status.VALID)
				.constraint("old_rows", ConstraintState.Status.NOT_VALIDATED)
				.constraint("off", ConstraintState.Status.NOT_ENFORCED);
		final HealthCheckResult result = check(reader, HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT008 old_rows", "HLT009 off"), ids(result));
		assertTrue(result.policyPassed(), "a warning and an information");
		assertEquals("Validate it.", result.findings().getFirst().action());
		assertEquals(3, coverage(result, "HLT008").checkedObjects());
		assertEquals(List.of("HLT009 off"), ids(check(reader,
				options(List.of("HLT009"), List.of(), List.of(), HealthCheckOptions.DEFAULT_POLICY))));
		assertTrue(ids(check(reader,
				options(List.of(), List.of(), List.of("app.t.o*"), HealthCheckOptions.DEFAULT_POLICY))).isEmpty());
	}

	@Test
	void reportsOnlyTheMoreSevereUsageRule() throws Exception {
		final HealthCheckResult result = check(new Reader().sequence("app", "low", 70).sequence("app", "warn", 71)
				.sequence("app", "error", 86).sequence("app", "gone", 101), HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT001 warn", "HLT002 error", "HLT002 gone"), ids(result));
		assertFalse(result.policyPassed());
		final DiagnosticFinding gone = result.findings().get(2);
		assertTrue(gone.reason().startsWith("No value is left"), gone.reason());
		assertTrue(gone.reason().contains("No column that uses this sequence is known"), gone.reason());
		assertEquals(EvidenceMethod.DATABASE_CATALOG, gone.evidence());
		assertEquals("0", gone.provenance().get("remainingValues"));
		assertEquals(4, result.coverage().getFirst().checkedObjects());
	}

	@Test
	void warningAlonePassesTheDefaultPolicy() throws Exception {
		assertTrue(check(new Reader().sequence("app", "warn", 71), HealthCheckOptions.DEFAULT).policyPassed());
	}

	@Test
	void unreadableSequenceFailsByDefaultAndCanBeExcluded() throws Exception {
		final Reader reader = new Reader().sequence("app", "secret", null);
		final HealthCheckResult result = check(reader, HealthCheckOptions.DEFAULT);
		assertEquals(2, result.indeterminate().size());
		assertFalse(result.policyPassed());
		assertEquals("secret", result.subjects().get(result.indeterminate().getFirst().changeId()).name());

		final HealthCheckResult excluded = check(reader,
				options(List.of(), List.of(), List.of("app.secret"), HealthCheckOptions.DEFAULT_POLICY));
		assertTrue(excluded.policyPassed());
		assertEquals(1, excluded.coverage().getFirst().excludedObjects());
		assertEquals(0, excluded.coverage().getFirst().checkedObjects());

		assertTrue(check(reader, options(List.of(), List.of(), List.of(), DiagnosticPolicy.DEFAULT)).policyPassed());
	}

	@Test
	void hiddenObjectsMakeEveryRuleIndeterminate() throws Exception {
		final Reader reader = new Reader().sequence("app", "seen", 90);
		reader.incomplete = "hidden";
		final HealthCheckResult result = check(reader, HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT002 seen"), ids(result));
		assertEquals(8, result.indeterminate().size());
		assertTrue(result.coverage().stream().filter(item -> !item.ruleId().equals("HLT004"))
				.allMatch(item -> item.status() == HealthRuleCoverage.Status.INCOMPLETE));
	}

	@Test
	void indexStates() throws Exception {
		final HealthCheckResult result = check(new Reader().index("t", "ok", IndexState.Status.USABLE)
				.index("t", "bad", IndexState.Status.INVALID).index("t", "busy", IndexState.Status.UNDECIDED)
				.index("p", "part", IndexState.Status.INCOMPLETE_PARTITIONED), HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT003 bad", "HLT005 part"), ids(result));
		assertEquals(DiagnosticSeverity.INFO, result.findings().get(1).effectiveSeverity());
		assertEquals(1, result.indeterminate().size());
	}

	@Test
	void wraparound() throws Exception {
		final Reader reader = new Reader().database("low", 499, 0).database("warn", 500, 0).database("error", 0, 750)
				.database("both", 600, 800).database("gone", 1200, 0);
		final HealthCheckResult result = check(reader, HealthCheckOptions.DEFAULT);
		assertEquals(List.of("HLT006 warn", "HLT007 error", "HLT007 both", "HLT007 gone"), ids(result));
		assertFalse(result.policyPassed());
		final DiagnosticFinding warn = result.findings().getFirst();
		assertEquals("50.00% of the transaction IDs are used; 500 left before wraparound, and the server refuses new "
				+ "ones shortly before that. Autovacuum has had to clean up since an age of 200, so it is blocked or "
				+ "cannot keep up. Oldest tables: t.", warn.reason());
		assertEquals("500", warn.provenance().get("transactionIdAge"));
		assertEquals("0.00", warn.provenance().get("multixactIdUsedPercent"));
		final String both = result.findings().get(2).reason();
		assertTrue(both.contains("60.00% of the transaction IDs") && both.contains("80.00% of the multixact IDs"), both);
		assertEquals(5, coverage(result, "HLT007").checkedObjects());
	}

	/** A setting for the objects of a schema must not switch off the wraparound rules. */
	@Test
	void schemasDoNotApplyToDatabases() throws Exception {
		final Reader reader = new Reader().sequence("app", "a", 1).database("db", 800, 0).database("other", 800, 0);
		final HealthCheckResult result = check(reader,
				options(List.of(), List.of("app"), List.of("other"), HealthCheckOptions.DEFAULT_POLICY));
		assertEquals(List.of("HLT007 db"), ids(result));
		assertTrue(result.configurationDiagnostics().isEmpty());
		assertEquals(1, coverage(result, "HLT007").excludedObjects());
		assertEquals(List.of("HLT006 db", "HLT006 other"), ids(check(reader,
				options(List.of("HLT006"), List.of(), List.of(), HealthCheckOptions.DEFAULT_POLICY))));
	}

	@Test
	void unsupportedRuleFailsOnlyWhenRequested() throws Exception {
		final Reader reader = new Reader();
		final HealthCheckResult all = check(reader, HealthCheckOptions.DEFAULT);
		assertTrue(all.policyPassed());
		assertEquals(HealthRuleCoverage.Status.UNSUPPORTED, all.coverage().get(3).status());
		final HealthCheckResult requested = check(reader,
				options(List.of("HLT001", "HLT004"), List.of(), List.of(), HealthCheckOptions.DEFAULT_POLICY));
		assertFalse(requested.policyPassed());
		assertTrue(requested.policyResult().reasons().getFirst().contains("HLT004"));
	}

	@Test
	void unsupportedDatabaseNeverPasses() throws Exception {
		assertFalse(check(null, HealthCheckOptions.DEFAULT).policyPassed());
	}

	@Test
	void schemasAndPatterns() throws Exception {
		final Reader reader = new Reader().sequence("app", "a", 90).sequence("other", "b", 90)
				.index("legacy_x", "i1", IndexState.Status.INVALID).index("t", "i2", IndexState.Status.INVALID)
				.index("t", "i3", IndexState.Status.INVALID);
		final HealthCheckResult result = check(reader, options(List.of(), List.of("app", "none"),
				List.of("app.legacy_*", "app.t.i2", "app.zzz"), HealthCheckOptions.DEFAULT_POLICY));
		assertEquals(List.of("HLT002 a", "HLT003 i3"), ids(result));
		assertEquals(
				List.of(DatabaseHealthCheck.UNMATCHED_SCHEMA + " WARNING", DatabaseHealthCheck.UNUSED_EXCLUDE + " INFO"),
				result.configurationDiagnostics().stream().map(item -> item.code() + " " + item.severity()).toList());
	}

	@Test
	void severityOverrideKeepsTheTwoLevelsApartAndSuppressionApplies() throws Exception {
		final DiagnosticPolicy policy = new DiagnosticPolicy(SeverityThreshold.ERROR, true,
				Map.of("HLT001", DiagnosticSeverity.INFO),
				List.of(new DiagnosticSuppression("known", "HLT002",
						new DiagnosticTarget(null, "app", "SEQUENCE", null, "error"), "accepted")));
		final HealthCheckResult result = check(
				new Reader().sequence("app", "warn", 75).sequence("app", "error", 90),
				options(List.of(), List.of(), List.of(), policy));
		assertEquals(DiagnosticSeverity.INFO, result.findings().get(0).effectiveSeverity());
		assertEquals(DiagnosticSeverity.ERROR, result.findings().get(1).effectiveSeverity());
		assertTrue(result.policyPassed());
		assertEquals(1, result.suppressed());
	}

	@Test
	void sharedDefaultPolicyIsUnchanged() {
		assertFalse(DiagnosticPolicy.DEFAULT.failOnIndeterminate());
		assertTrue(HealthCheckOptions.DEFAULT_POLICY.failOnIndeterminate());
	}

	@Test
	void invalidOptions() {
		assertThrows(DiagnosticConfigurationException.class,
				() -> options(List.of("HLT999"), List.of(), List.of(), DiagnosticPolicy.DEFAULT));
		assertThrows(DiagnosticConfigurationException.class,
				() -> options(List.of(), List.of(" "), List.of(), DiagnosticPolicy.DEFAULT));
		for (final int[] pair : new int[][] { { 0, 85 }, { 85, 85 }, { 90, 85 }, { 70, 101 } }) {
			assertThrows(DiagnosticConfigurationException.class,
					() -> new HealthCheckOptions(List.of(), List.of(), List.of(), BigDecimal.valueOf(pair[0]),
							BigDecimal.valueOf(pair[1]), BigDecimal.valueOf(50), BigDecimal.valueOf(75),
							Duration.ofSeconds(1), DiagnosticPolicy.DEFAULT));
			assertTrue(assertThrows(DiagnosticConfigurationException.class,
					() -> new HealthCheckOptions(List.of(), List.of(), List.of(), BigDecimal.valueOf(70),
							BigDecimal.valueOf(85), BigDecimal.valueOf(pair[0]), BigDecimal.valueOf(pair[1]),
							Duration.ofSeconds(1), DiagnosticPolicy.DEFAULT)).getMessage()
					.contains("wraparoundWarnAtPercent"));
		}
		assertThrows(DiagnosticConfigurationException.class,
				() -> new HealthCheckOptions(List.of(), List.of(), List.of(), BigDecimal.ONE, BigDecimal.TEN,
						BigDecimal.ONE, BigDecimal.TEN, Duration.ZERO, DiagnosticPolicy.DEFAULT));
	}
}
