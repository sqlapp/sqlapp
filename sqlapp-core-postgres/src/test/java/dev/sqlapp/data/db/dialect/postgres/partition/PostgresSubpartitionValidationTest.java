/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

class PostgresSubpartitionValidationTest {

	private final PostgresPartitionInspector inspector = new PostgresPartitionInspector();
	private final PartitionPolicy policy = new PartitionPolicy("monthly", "app", "events", PartitionInterval.MONTH,
			ZoneOffset.UTC, 1, null, null, null, null, null, null, "created_at", null,
			new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
	private final PartitionKey key = PartitionKey.column("created_at", LocalDate.class);

	private List<Table> tables(int modulus) {
		Table parent = new Table("events");
		parent.setSchemaName("app");
		parent.getColumns().add(new Column("tenant_id").setDataType(DataType.INT));
		parent.getColumns().add(new Column("TENANT_ID").setDataType(DataType.INT));
		parent.getColumns().add(new Column("region_id").setDataType(DataType.INT));
		Table period = new Table("events_p202606");
		period.setSchemaName("app");
		period.setPartitionParent(parent, "'2026-06-01'", "'2026-07-01'");
		period.toPartitioning();
		period.getPartitioning().setPartitioningType(PartitioningType.Hash);
		period.getPartitioning().getPartitioningColumns().add("tenant_id");
		List<Table> tables = new ArrayList<>(List.of(parent, period));
		for (int i = 0; i < 4; i++) {
			Table leaf = new Table("events_p202606_h" + i);
			leaf.setSchemaName("app");
			leaf.setPartitionParent(period, null, null);
			leaf.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
					"FOR VALUES WITH (modulus " + modulus + ", remainder " + i + ")");
			tables.add(leaf);
		}
		return tables;
	}

	private List<PartitionPlanIssue> validate(List<Table> tables) {
		return inspector.validateExistingPartitioning(tables.getFirst(), policy, key, tables);
	}

	@Test
	void acceptsCompleteHashCoverage() {
		assertTrue(validate(tables(4)).isEmpty());
	}

	@Test
	void rejectsMultipleKeyColumnsAndExpressions() {
		List<Table> tables = tables(4);
		tables.get(1).getPartitioning().getPartitioningColumns().add("region_id");
		assertFalse(validate(tables).isEmpty());
		tables.get(1).getPartitioning().getPartitioningColumns().clear();
		tables.get(1).getPartitioning().getPartitioningColumns().addExpression("tenant_id");
		assertFalse(validate(tables).isEmpty());
	}

	@Test
	void distinguishesQuotedCaseSensitiveColumns() {
		List<Table> tables = tables(4);
		tables.get(1).getPartitioning().getPartitioningColumns().clear();
		tables.get(1).getPartitioning().getPartitioningColumns().add("TENANT_ID");
		assertFalse(validate(tables).isEmpty());
	}

	@Test
	void resolvesAnUnambiguousShortSpellingBeforeGeneratingSql() {
		List<Table> tables = tables(4);
		tables.getFirst().getColumns().remove("tenant_id");
		tables.get(1).getPartitioning().getPartitioningColumns().clear();
		tables.get(1).getPartitioning().getPartitioningColumns().add("TENANT_ID");
		assertTrue(validate(tables).isEmpty());
		var factory = new PostgresPartitionDdlFactory(DialectHolder.postgreSQL160);
		Table partition = new Table("events_p202607");
		partition.setSchemaName("app");
		var bound = PartitionBound.range(List.of(PartitionBoundValue.of("2026-07-01", LocalDate.of(2026, 7, 1))),
				List.of(PartitionBoundValue.of("2026-08-01", LocalDate.of(2026, 8, 1))), null);
		tables.getFirst().getColumns().add(new Column("created_at").setDataType(DataType.DATE));
		tables.getFirst().toPartitioning();
		tables.getFirst().getPartitioning().setPartitioningType(PartitioningType.Range);
		tables.getFirst().getPartitioning().getPartitioningColumns().add("created_at");
		assertTrue(factory.createPartition(tables.getFirst(), partition, bound, policy).getFirst().getSqlText()
				.contains("PARTITION BY HASH (\"TENANT_ID\")"));
	}

	@Test
	void rejectsMissingHashSpaceAndUnreadableBounds() {
		assertFalse(validate(tables(8)).isEmpty());
		List<Table> tables = tables(4);
		tables.get(2).getSpecifics().remove(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		assertFalse(validate(tables).isEmpty());
	}

	@Test
	void rejectsDuplicateRemainders() {
		List<Table> tables = tables(4);
		tables.get(2).getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
				"FOR VALUES WITH (modulus 4, remainder 1)");
		assertFalse(validate(tables).isEmpty());
	}
}
