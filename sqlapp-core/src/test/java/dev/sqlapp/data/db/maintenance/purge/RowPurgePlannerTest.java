package dev.sqlapp.data.db.maintenance.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Code;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Severity;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

class RowPurgePlannerTest {

	private static final Instant NOW = Instant.parse("2026-12-24T12:34:56Z");
	private static final RowPurgeBatchStrategy NATIVE = new RowPurgeBatchStrategy("native",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);
	private static final RowPurgeBatchStrategy KEY = new RowPurgeBatchStrategy("key",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, true, true);
	private final RowPurgePlanner planner = new RowPurgePlanner();

	private static Table table(String catalog, String schema) {
		Table table = new Table("jobs");
		table.setCatalogName(catalog);
		table.setSchemaName(schema);
		table.setId("table-42");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.DATE));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		table.getIndexes().add(new Index("ix_expiry", table.getColumns().get("created_at")).setEnabled(true));
		return table;
	}

	private static RowPurgeTableMetadata metadata(Table table, RowPurgeBatchStrategy strategy) {
		return new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, strategy,
				table.getIndexes().stream().map(Index::getName).collect(Collectors.toSet()), List.of(), List.of(),
				List.of());
	}

	private static RowPurgePolicy policy(String id, String catalog, String schema, List<RowPurgeFilter> filters,
			boolean requireIndex, ForeignKeyPolicy fk, boolean skipLocked) {
		return new RowPurgePolicy(id, catalog, schema, "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, requireIndex, fk,
						skipLocked, 0));
	}

	private static RowPurgePolicy policy() {
		return policy("jobs", null, null, List.of(), true, ForeignKeyPolicy.DENY, false);
	}

	private static boolean has(RowPurgePlan plan, Code code) {
		return plan.issues().stream().anyMatch(i -> i.code() == code);
	}

	@Test
	void plansKeylessNativeDeletionWithoutAuthorizingExecution() {
		Table table = table("catalog", "public");
		RowPurgePlan plan = planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW);
		assertEquals(RowPurgePlan.Status.CHANGES, plan.status());
		assertFalse(plan.hasErrors());
		assertFalse(plan.readyForExecution());
		assertEquals(LocalDate.of(2026, 9, 25), plan.cutoff().value());
		assertEquals("catalog", plan.target().catalogName());
		assertEquals("public", plan.target().schemaName());
		assertEquals("table-42", plan.target().tableId());
		assertTrue(plan.target().rowIdentityColumns().isEmpty());
		table.setName("changed_after_planning");
		assertEquals("jobs", plan.target().tableName());
		assertThrows(UnsupportedOperationException.class, () -> plan.issues().clear());
	}

	@Test
	void requiresAKeyOnlyForTheKeyStrategyAndSupportsCompositeNonNullKeys() {
		Table table = table(null, "public");
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		table.getColumns().add(new Column("tenant").setDataType(DataType.INT).setNotNull(true));
		table.getIndexes().add(new Index("uk_jobs", table.getColumns().get("tenant"), table.getColumns().get("id"))
				.setEnabled(true).setUnique(true));
		RowPurgePlan plan = planner.plan(policy(), List.of(metadata(table, KEY)), NOW);
		assertFalse(plan.hasErrors());
		assertEquals(List.of("tenant", "id"), plan.target().rowIdentityColumns());
		table.getColumns().get("tenant").setNotNull(false);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
	}

	@Test
	void prefersAnEnforcedNonDeferredPrimaryKeyAndRejectsUnknownEnforcement() {
		Table table = table(null, "public");
		UniqueConstraint primary = new UniqueConstraint("pk_jobs", true, table.getColumns().get("id"));
		primary.setEnforced(true).setValidated(true);
		primary.setDeferrability(Deferrability.NotDeferrable);
		table.getConstraints().add(primary);
		assertEquals(List.of("id"),
				planner.plan(policy(), List.of(metadata(table, KEY)), NOW).target().rowIdentityColumns());
		primary.setEnforced(null);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		primary.setEnforced(true).setValidated(true);
		primary.setDeferrability(Deferrability.InitiallyDeferred);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
	}

	@Test
	void rejectsPartialDisabledAndExpressionUniqueIndexes() {
		Table table = table(null, "public");
		Index unique = new Index("uk_jobs", table.getColumns().get("id")).setUnique(true).setEnabled(true);
		table.getIndexes().add(unique);
		unique.setWhere("id > 0");
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		unique.setWhere(null).setEnabled(false);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		unique.setEnabled(true);
		unique.getColumns().getFirst().setExpression("abs(id)");
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
	}

	@Test
	void requiresConfirmedValidationButAllowsAnIndependentVerifiedIndexForUnknownState() {
		Table table = table(null, "public");
		table.getColumns().get("id").setNotNull(true);
		UniqueConstraint constraint = new UniqueConstraint("uk_jobs_constraint", false, table.getColumns().get("id"));
		constraint.setEnforced(true).setValidated(true).setDeferrability(Deferrability.NotDeferrable);
		constraint.setIndexName("uk_jobs");
		constraint.addColumn("id");
		table.getConstraints().add(constraint);
		assertFalse(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		for (Boolean validated : new Boolean[] { null, false }) {
			constraint.setValidated(validated);
			assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		}
		table.getIndexes().add(new Index("uk_jobs", table.getColumns().get("id")).setUnique(true));
		for (Boolean enforced : new Boolean[] { null, true, false }) {
			for (Boolean validated : new Boolean[] { null, true, false }) {
				constraint.setEnforced(enforced).setValidated(validated);
				assertEquals(Boolean.FALSE.equals(enforced) || Boolean.FALSE.equals(validated),
						has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
			}
		}
	}

	@Test
	void aDeferredConstraintsBackingIndexCannotBypassTheKeyCheck() {
		Table table = table(null, "public");
		Index index = new Index("uk_jobs", table.getColumns().get("id")).setUnique(true).setEnabled(true);
		table.getIndexes().add(index);
		UniqueConstraint constraint = new UniqueConstraint("uk_jobs_constraint", false, table.getColumns().get("id"));
		constraint.setIndexName("uk_jobs");
		constraint.setEnforced(true).setValidated(true);
		constraint.setDeferrability(Deferrability.InitiallyDeferred);
		table.getConstraints().add(constraint);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
	}

	@Test
	void unvalidatedNotNullCannotMakeANullableUniqueIndexSafe() {
		Table table = table(null, "public");
		table.getIndexes().add(new Index("uk_jobs", table.getColumns().get("id")).setUnique(true));
		var constraint = new dev.sqlapp.data.schemas.NotNullConstraint("nn_id", table.getColumns().get("id"))
				.setEnforced(true).setValidated(false);
		table.getConstraints().add(constraint);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
		constraint.setValidated(true);
		assertFalse(has(planner.plan(policy(), List.of(metadata(table, KEY)), NOW), Code.NO_UNIQUE_KEY));
	}

	@Test
	void resolvesCatalogAndSchemaWithoutGuessingAcrossAmbiguousOrCaseDistinctNames() {
		var first = metadata(table("a", "public"), NATIVE);
		var second = metadata(table("b", "public"), NATIVE);
		assertTrue(has(planner.plan(policy(), List.of(first, second), NOW), Code.AMBIGUOUS_TABLE));
		var qualified = policy("a", "a", "public", List.of(), true, ForeignKeyPolicy.DENY, false);
		assertFalse(planner.plan(qualified, List.of(first, second), NOW).hasErrors());
		assertTrue(has(planner.plan(qualified, List.of(second), NOW), Code.TABLE_NOT_FOUND));
		second.table().setName("Jobs");
		assertTrue(has(planner.plan(policy(), List.of(second), NOW), Code.TABLE_NOT_FOUND));
	}

	@Test
	void stopsBothDuplicateIdsButOnlyWarnsForDuplicateResolvedTargets() {
		var input = List.of(metadata(table(null, "public"), NATIVE));
		List<RowPurgePlan> duplicateIds = planner.plan(List.of(policy(), policy()), input, NOW);
		assertTrue(duplicateIds.stream().allMatch(p -> has(p, Code.DUPLICATE_POLICY_ID) && p.hasErrors()));
		RowPurgePolicy second = policy("other", null, "public", List.of(), true, ForeignKeyPolicy.DENY, false);
		List<RowPurgePlan> duplicates = planner.plan(List.of(policy(), second), input, NOW);
		assertTrue(duplicates.stream().allMatch(p -> has(p, Code.DUPLICATE_TABLE_TARGET) && !p.hasErrors()));
	}

	@Test
	void convertsFiltersBeforeComparingDuplicateTargetsAndIgnoresAndOrder() {
		var count = new RowPurgeFilter("id", RowPurgeFilter.Operator.EQUALS, List.of(10));
		var status = new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"));
		var first = policy("first", null, null, List.of(count, status), true, ForeignKeyPolicy.DENY, false);
		var second = policy("second", null, null, List.of(status, count), true, ForeignKeyPolicy.DENY, false);
		var plans = planner.plan(List.of(first, second), List.of(metadata(table(null, "public"), NATIVE)), NOW);
		assertTrue(plans.stream().allMatch(p -> has(p, Code.DUPLICATE_TABLE_TARGET)));
		assertEquals(List.of(10L), plans.getFirst().filters().getFirst().values());
	}

	@Test
	void onlyEqualityFiltersCanPrecedeTheExpiryColumnInAnIndex() {
		Table table = table(null, "public");
		table.getIndexes().clear();
		table.getIndexes().add(
				new Index("ix_status_expiry", table.getColumns().get("status"), table.getColumns().get("created_at"))
						.setEnabled(true));
		for (RowPurgeFilter.Operator operator : List.of(RowPurgeFilter.Operator.IN, RowPurgeFilter.Operator.NOT_EQUALS,
				RowPurgeFilter.Operator.EQUALS)) {
			var filter = new RowPurgeFilter("status", operator, List.of("CLOSED"));
			var policy = policy("jobs", null, null, List.of(filter), true, ForeignKeyPolicy.DENY, false);
			assertEquals(operator != RowPurgeFilter.Operator.EQUALS,
					has(planner.plan(policy, List.of(metadata(table, NATIVE)), NOW), Code.MISSING_INDEX));
		}
	}

	@Test
	void doesNotAssumeUnknownPartialDisabledOrIncludedIndexesAreUsable() {
		Table table = table(null, "public");
		Index index = table.getIndexes().getFirst();
		var unknown = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, NATIVE, Set.of(), List.of(),
				List.of(), List.of());
		assertTrue(has(planner.plan(policy(), List.of(unknown), NOW), Code.MISSING_INDEX));
		index.setWhere("status = 'CLOSED'");
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW), Code.MISSING_INDEX));
		index.setWhere(null).setEnabled(false);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW), Code.MISSING_INDEX));
		index.setEnabled(true);
		index.getColumns().getFirst().setIncludedColumn(true);
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW), Code.MISSING_INDEX));
		var relaxed = policy("small", null, null, List.of(), false, ForeignKeyPolicy.DENY, false);
		RowPurgePlan plan = planner.plan(relaxed, List.of(metadata(table, NATIVE)), NOW);
		assertFalse(plan.hasErrors());
		assertTrue(has(plan, Code.MISSING_INDEX));
	}

	@Test
	void filterConversionUsesSharedConvertersAndDoesNotSilentlyConvertInvalidValuesToNull() {
		Table table = table(null, "public");
		var valid = new RowPurgeFilter("id", RowPurgeFilter.Operator.EQUALS, List.of(new BigDecimal("10.9")));
		var invalid = new RowPurgeFilter("id", RowPurgeFilter.Operator.EQUALS, List.of("invalid-integer"));
		var first = policy("first", null, null, List.of(valid), true, ForeignKeyPolicy.DENY, false);
		assertEquals(List.of(10L),
				planner.plan(first, List.of(metadata(table, NATIVE)), NOW).filters().getFirst().values());
		var second = policy("second", null, null, List.of(invalid), true, ForeignKeyPolicy.DENY, false);
		assertTrue(has(planner.plan(second, List.of(metadata(table, NATIVE)), NOW), Code.INVALID_FILTER));
		table.getColumns().get("id").setConverter(value -> null);
		assertTrue(has(planner.plan(first, List.of(metadata(table, NATIVE)), NOW), Code.INVALID_FILTER));
	}

	@Test
	void rejectsMissingExpiryAndFilterColumnsAndUnsupportedTypes() {
		Table table = table(null, "public");
		table.getColumns().get("created_at").setDataType(DataType.TIME);
		assertEquals(RowPurgePlan.Status.UNSUPPORTED,
				planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW).status());
		table.getColumns().remove("created_at");
		RowPurgePlan plan = planner.plan(policy(), List.of(metadata(table, NATIVE)), NOW);
		assertTrue(has(plan, Code.COLUMN_NOT_FOUND));
		assertNull(plan.cutoff());
		var missing = policy("x", null, null,
				List.of(new RowPurgeFilter("missing", RowPurgeFilter.Operator.IS_NULL, List.of())), true,
				ForeignKeyPolicy.DENY, false);
		assertTrue(has(planner.plan(missing, List.of(metadata(table, NATIVE)), NOW), Code.INVALID_FILTER));
	}

	@ParameterizedTest
	@EnumSource(CascadeRule.class)
	void enforcesEachIncomingForeignKeyPolicy(CascadeRule rule) {
		Table table = table(null, "public");
		Table child = new Table("child");
		child.setSchemaName("public");
		child.getColumns().add(new Column("job_id").setDataType(DataType.BIGINT));
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_job", child.getColumns().get("job_id"),
				table.getColumns().get("id"));
		fk.setDeleteRule(rule);
		child.getConstraints().add(fk);
		var meta = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, NATIVE, Set.of("ix_expiry"),
				List.of(fk), List.of(), List.of());
		assertTrue(has(planner.plan(policy(), List.of(meta), NOW), Code.REFERENCED_BY_FOREIGN_KEY));
		var restrict = policy("r", null, null, List.of(), true, ForeignKeyPolicy.ALLOW_RESTRICT, false);
		boolean cascade = rule != CascadeRule.None && rule != CascadeRule.Restrict;
		assertEquals(cascade, planner.plan(restrict, List.of(meta), NOW).hasErrors());
		var allow = policy("c", null, null, List.of(), true, ForeignKeyPolicy.ALLOW_CASCADE, false);
		RowPurgePlan allowed = planner.plan(allow, List.of(meta), NOW);
		assertFalse(allowed.hasErrors());
		assertTrue(has(allowed, Code.FOREIGN_KEY_PRESENT));
		assertTrue(allowed.issues().stream()
				.anyMatch(i -> i.message().contains("child") && i.message().contains("direct-row caps")));
	}

	@Test
	void retainsMetadataErrorsAndTriggerWarningsAndDoesNotInferCapabilities() {
		Table table = table(null, "public");
		RowPurgePlanIssue unknown = new RowPurgePlanIssue(Severity.ERROR, Code.UNSUPPORTED,
				"Trigger metadata unavailable");
		var meta = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, NATIVE, Set.of("ix_expiry"),
				List.of(), List.of("audit_delete"), List.of(unknown));
		RowPurgePlan plan = planner.plan(policy(), List.of(meta), NOW);
		assertTrue(plan.hasErrors());
		assertTrue(has(plan, Code.DELETE_TRIGGER_PRESENT));
		assertTrue(plan.issues().contains(unknown));
		var skip = policy("s", null, null, List.of(), true, ForeignKeyPolicy.DENY, true);
		assertTrue(has(planner.plan(skip, List.of(metadata(table, NATIVE)), NOW), Code.UNSUPPORTED_OPTION));
		assertTrue(has(planner.plan(policy(), List.of(metadata(table, null)), NOW), Code.UNSUPPORTED));
		var locator = new RowPurgeBatchStrategy("locator", RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, true,
				false);
		var partitioned = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.PARTITIONED, locator,
				Set.of("ix_expiry"), List.of(), List.of(), List.of());
		assertTrue(has(planner.plan(policy(), List.of(partitioned), NOW), Code.UNSUPPORTED));
	}

	@Test
	void unknownFkRulesAndUnsupportedTableKindsCannotPassAsSafe() {
		Table table = table(null, "public");
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_unknown");
		fk.setDeleteRule((CascadeRule) null);
		var meta = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, NATIVE, Set.of("ix_expiry"),
				List.of(fk), List.of(), List.of());
		var allow = policy("c", null, null, List.of(), true, ForeignKeyPolicy.ALLOW_CASCADE, false);
		assertTrue(has(planner.plan(allow, List.of(meta), NOW), Code.FOREIGN_KEY_RULE_UNKNOWN));
		var unsupported = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.UNSUPPORTED, NATIVE,
				Set.of("ix_expiry"), List.of(), List.of(), List.of());
		assertEquals(RowPurgePlan.Status.UNSUPPORTED, planner.plan(policy(), List.of(unsupported), NOW).status());
	}

	@Test
	void temporalFilterValuesAreImmutableAndBinaryValuesAreNotAcceptedSilently() {
		Table table = table(null, "public");
		var date = new RowPurgeFilter("created_at", RowPurgeFilter.Operator.EQUALS, List.of("2026-01-02"));
		var policy = policy("date", null, null, List.of(date), true, ForeignKeyPolicy.DENY, false);
		RowPurgePlan plan = planner.plan(policy, List.of(metadata(table, NATIVE)), NOW);
		assertFalse(plan.hasErrors());
		assertEquals(List.of(LocalDate.of(2026, 1, 2)), plan.filters().getFirst().values());
		table.getColumns().get("status").setDataType(DataType.VARBINARY);
		var binary = new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("bytes"));
		var binaryPolicy = policy("binary", null, null, List.of(binary), true, ForeignKeyPolicy.DENY, false);
		assertTrue(has(planner.plan(binaryPolicy, List.of(metadata(table, NATIVE)), NOW), Code.INVALID_FILTER));
	}

	@Test
	void reportOnlyPrecedesUncountedChangesButNotValidationFailures() {
		var meta = metadata(table(null, "public"), NATIVE);
		RowPurgePlan plan = planner.plan(policy().withAction(null), List.of(meta), NOW);
		assertEquals(RowPurgePlan.Status.REPORT_ONLY, plan.status());
		assertNotNull(plan.cutoff());
		meta.table().getIndexes().clear();
		assertEquals(RowPurgePlan.Status.VALIDATION_FAILED,
				planner.plan(policy().withAction(null), List.of(meta), NOW).status());
	}

	@Test
	void retainsStructuredDstAndAlignmentDiagnostics() {
		Table table = table(null, "public");
		RowPurgePolicy exact = new RowPurgePolicy("month", null, null, "jobs", "created_at",
				ZoneId.of("America/New_York"), new RowPurgeRetention(RowPurgeRetention.Unit.MONTH, 1),
				BoundaryAlignment.EXACT, List.of(), null, null);
		assertTrue(has(planner.plan(exact, List.of(metadata(table, NATIVE)), NOW), Code.UNSUPPORTED_ALIGNMENT));
		table.getColumns().get("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE);
		assertTrue(has(planner.plan(exact, List.of(metadata(table, NATIVE)), Instant.parse("2026-04-08T06:30:00Z")),
				Code.LOCAL_TIME_NOT_UNIQUE));
	}

	@Test
	void distinctResolvedFiltersAreNotDuplicateTargets() {
		var closed = policy("closed", null, null,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))), true,
				ForeignKeyPolicy.DENY, false);
		var cancelled = policy("cancelled", null, null,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("CANCELLED"))), true,
				ForeignKeyPolicy.DENY, false);
		var plans = planner.plan(List.of(closed, cancelled), List.of(metadata(table(null, "public"), NATIVE)), NOW);
		assertTrue(plans.stream().allMatch(p -> !has(p, Code.DUPLICATE_TABLE_TARGET) && !p.hasErrors()));
	}

	@Test
	void snapshotsMetadataCollectionsAndRequiresExplicitCompleteness() {
		List<String> triggers = new ArrayList<>();
		var meta = new RowPurgeTableMetadata(table(null, "public"), RowPurgeTableMetadata.Kind.REGULAR, NATIVE,
				Set.of("ix_expiry"), List.of(), triggers, List.of());
		triggers.add("later");
		assertTrue(meta.deleteTriggerNames().isEmpty());
		assertThrows(NullPointerException.class, () -> new RowPurgeTableMetadata(meta.table(), meta.kind(), NATIVE,
				Set.of(), null, List.of(), List.of()));
	}

	@Test
	void autoBatchSizeUsesDialectRecommendationAndExplicitOverridesIt() {
		Table table = table(null, "public");
		var meta = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, NATIVE, Set.of("ix_expiry"),
				List.of(), List.of(), List.of(), 50000);
		RowPurgePolicy autoPolicy = new RowPurgePolicy("auto", null, null, "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 30), null, List.of(), RowPurgeAction.DELETE,
				RowPurgePolicy.Execution.DEFAULT);
		RowPurgePlan autoPlan = planner.plan(autoPolicy, List.of(meta), NOW);
		assertEquals(50000, autoPlan.target().batchSize());

		RowPurgePolicy explicitPolicy = new RowPurgePolicy("fixed", null, null, "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 30), null, List.of(), RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(2500, 100000, Duration.ofMinutes(10), Duration.ZERO, true,
						ForeignKeyPolicy.DENY, false, 0));
		RowPurgePlan explicitPlan = planner.plan(explicitPolicy, List.of(meta), NOW);
		assertEquals(2500, explicitPlan.target().batchSize());
	}
}
