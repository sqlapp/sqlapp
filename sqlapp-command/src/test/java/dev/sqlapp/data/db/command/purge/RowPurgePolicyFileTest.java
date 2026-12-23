package dev.sqlapp.data.db.command.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.purge.BoundaryAlignment;
import dev.sqlapp.data.db.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.purge.RowPurgeAction;
import dev.sqlapp.data.db.purge.RowPurgeFilter;
import dev.sqlapp.data.db.purge.RowPurgePolicy;
import dev.sqlapp.data.db.purge.RowPurgeRetention;
import dev.sqlapp.data.db.command.exceptions.CommandException;

class RowPurgePolicyFileTest {

	private static final String MINIMAL = """
			policies:
			  - id: jobs
			    table: public.job_history
			    column: created_at
			    timeZone: Asia/Tokyo
			    retention: { days: 90 }
			""";

	@Test
	void readsTheCommonPathWithoutEnablingDeletion() {
		RowPurgePolicy policy = RowPurgePolicyFile.read(MINIMAL).getFirst();
		assertEquals("jobs", policy.id());
		assertEquals("public", policy.schemaName());
		assertEquals("job_history", policy.tableName());
		assertEquals("created_at", policy.column());
		assertEquals("Asia/Tokyo", policy.timeZone().getId());
		assertEquals(new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), policy.retention());
		assertEquals(BoundaryAlignment.DAY_START, policy.boundaryAlignment());
		assertNull(policy.action());
		assertEquals(RowPurgePolicy.Execution.DEFAULT, policy.execution());
		assertEquals(RowPurgeAction.DELETE,
				RowPurgePolicyFile.read(MINIMAL + "    action: DELETE\n").getFirst().action());
	}

	@Test
	void readsEveryAdvancedSettingAndStructuredOperator() {
		RowPurgePolicy policy = RowPurgePolicyFile.read(MINIMAL + """
				    action: DELETE
				    boundaryAlignment: EXACT
				    batchSize: 20
				    maxRowsPerRun: 7
				    maxDurationPerTable: PT1M
				    pauseBetweenBatches: PT0.1S
				    requireIndex: false
				    foreignKeyPolicy: ALLOW_RESTRICT
				    skipLocked: true
				    maxRetriesPerBatch: 2
				    filters:
				      - column: status
				        in: [CLOSED, CANCELLED]
				      - column: archived_at
				        isNull: false
				      - column: deleted_at
				        isNull: true
				      - column: counter
				        notEquals: 3
				      - column: price
				        equals: 1234567890.1234567890123456789
				      - column: enabled
				        equals: true
				""").getFirst();
		assertEquals(BoundaryAlignment.EXACT, policy.boundaryAlignment());
		assertEquals(new RowPurgePolicy.Execution(20, 7, Duration.ofMinutes(1), Duration.ofMillis(100), false,
				ForeignKeyPolicy.ALLOW_RESTRICT, true, 2), policy.execution());
		assertEquals(List.of("CLOSED", "CANCELLED"), policy.filters().get(0).values());
		assertEquals(RowPurgeFilter.Operator.IS_NOT_NULL, policy.filters().get(1).operator());
		assertEquals(RowPurgeFilter.Operator.IS_NULL, policy.filters().get(2).operator());
		assertEquals(List.of(BigInteger.valueOf(3)), policy.filters().get(3).values());
		assertEquals(List.of(new BigDecimal("1234567890.1234567890123456789")), policy.filters().get(4).values());
		assertEquals(List.of(true), policy.filters().get(5).values());
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "batchSize: 0 | batchSize", "batchSize: 100001 | batchSize",
			"batchSize: '10' | batchSize", "batchSize: 1.5 | batchSize", "batchSize: null | batchSize",
			"maxRowsPerRun: 0 | maxRowsPerRun", "maxRowsPerRun: 9223372036854775808 | maxRowsPerRun",
			"maxRetriesPerBatch: 6 | maxRetriesPerBatch", "maxDurationPerTable: PT0S | maxDurationPerTable",
			"maxDurationPerTable: PT25H | maxDurationPerTable", "pauseBetweenBatches: PT61S | pauseBetweenBatches",
			"pauseBetweenBatches: -PT1S | pauseBetweenBatches", "pauseBetweenBatches: P1M | pauseBetweenBatches",
			"requireIndex: 'true' | requireIndex", "skipLocked: 1 | skipLocked",
			"foreignKeyPolicy: ALLOW | foreignKeyPolicy", "action: DROP | action", "action: null | action",
			"boundaryAlignment: WEEK_START | boundaryAlignment", "where: '1=1' | where", "filters: null | filters" })
	void rejectsInvalidSettingsWithTheirPath(String setting, String field) {
		CommandException error = assertThrows(CommandException.class,
				() -> RowPurgePolicyFile.read(MINIMAL + "    " + setting + "\n"));
		assertTrue(error.getMessage().contains("policies[0]." + field), error.getMessage());
	}

	@ParameterizedTest
	@ValueSource(strings = { "equals: null", "notEquals: null", "equals: {}", "in: []", "in: [1, null]", "in: CLOSED",
			"isNull: 'false'", "equals: []", "unknown: value" })
	void rejectsInvalidFiltersWithTheirPath(String operator) {
		String yaml = MINIMAL + "    filters:\n      - column: status\n        " + operator + "\n";
		CommandException error = assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(yaml));
		assertTrue(error.getMessage().contains("policies[0].filters[0]"), error.getMessage());
	}

	@Test
	void rejectsMultipleFilterOperatorsAndOversizeInLists() {
		assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(MINIMAL + """
				    filters:
				      - column: status
				        equals: CLOSED
				        isNull: false
				"""));
		String values = String.join(", ", java.util.Collections.nCopies(101, "CLOSED"));
		assertThrows(CommandException.class, () -> RowPurgePolicyFile
				.read(MINIMAL + "    filters:\n      - column: status\n        in: [" + values + "]\n"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "policies: []", "policies: [", "policies: [null]", "policies: {}",
			"policies: []\nunknown: value" })
	void rejectsMissingOrMalformedPolicies(String yaml) {
		assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(yaml));
	}

	@Test
	void rejectsDuplicateYamlKeysAndPolicyIdsButDoesNotResolveTables() {
		assertThrows(CommandException.class,
				() -> RowPurgePolicyFile.read(MINIMAL + "    action: DELETE\n    action: DELETE\n"));
		assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(MINIMAL + "---\n" + MINIMAL));
		String second = MINIMAL.substring("policies:\n".length());
		assertTrue(assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(MINIMAL + second)).getMessage()
				.contains("policies[1].id"));
		List<RowPurgePolicy> policies = RowPurgePolicyFile.read(MINIMAL + second.replace("id: jobs", "id: jobs-2"));
		assertEquals(2, policies.size());
		assertThrows(UnsupportedOperationException.class, () -> policies.clear());
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "retention: { days: 90 } | retention: { days: -1 } | retention.days",
			"retention: { days: 90 } | retention: { days: 1, hours: 1 } | retention",
			"retention: { days: 90 } | retention: { weeks: 1 } | retention.weeks",
			"timeZone: Asia/Tokyo | timeZone: Mars/Base | timeZone",
			"timeZone: Asia/Tokyo | timeZone: '+09:00' | timeZone", "table: public.job_history | table: a.b.c | table",
			"column: created_at | column: null | column" })
	void rejectsInvalidRequiredFields(String before, String after, String field) {
		CommandException error = assertThrows(CommandException.class,
				() -> RowPurgePolicyFile.read(MINIMAL.replace(before, after)));
		assertTrue(error.getMessage().contains("policies[0]." + field), error.getMessage());
	}

	@Test
	void acceptsZeroRetentionAndChoosesDefaultsByUnit() {
		RowPurgePolicy policy = RowPurgePolicyFile.read(MINIMAL.replace("days: 90", "hours: 0")).getFirst();
		assertEquals(BoundaryAlignment.HOUR_START, policy.boundaryAlignment());
		assertEquals(0, policy.retention().amount());
		assertFalse(policy.execution().skipLocked());
		assertTrue(assertThrows(CommandException.class,
				() -> RowPurgePolicyFile
						.read(MINIMAL.replace("days: 90", "hours: 1") + "    boundaryAlignment: DAY_START\n"))
				.getMessage().contains("policies[0].boundaryAlignment"));
	}

	@Test
	void readsUtf8AndReportsUnreadableFiles(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("policies.yaml");
		Files.writeString(file, MINIMAL.replace("id: jobs", "id: 履歴"), StandardCharsets.UTF_8);
		assertEquals("履歴", RowPurgePolicyFile.read(file.toFile()).getFirst().id());
		assertThrows(CommandException.class, () -> RowPurgePolicyFile.read(directory.resolve("missing.yaml").toFile()));
	}
}
