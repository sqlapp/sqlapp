/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.aurora.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionInspector;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class AuroraPostgresPartitionMaintenanceTest {

	@Test
	void enablesExperimentalPostgresPartitionMaintenanceOnSupportedVersions() {
		for (Dialect dialect : new Dialect[] { new AuroraPostgres14(), new AuroraPostgres15(), new AuroraPostgres16(),
				new AuroraPostgres17() }) {
			assertInstanceOf(PostgresPartitionDdlFactory.class, dialect.createPartitionDdlFactory(),
					dialect.toString());
			assertInstanceOf(PostgresPartitionInspector.class, dialect.createPartitionInspector(), dialect.toString());
			assertInstanceOf(PostgresPartitionApplySupport.class, dialect.createPartitionApplySupport(),
					dialect.toString());
			Set<PartitionOperation> operations = dialect.createPartitionDdlFactory().supportedOperations();
			assertTrue(operations.contains(PartitionOperation.CREATE_RANGE), dialect.toString());
			assertTrue(operations.contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS), dialect.toString());
			assertTrue(operations.contains(PartitionOperation.DETACH), dialect.toString());
			assertTrue(operations.contains(PartitionOperation.DETACH_CONCURRENTLY), dialect.toString());
			assertTrue(operations.contains(PartitionOperation.ARCHIVE_TABLE), dialect.toString());
			assertTrue(operations.contains(PartitionOperation.DROP_TABLE), dialect.toString());
		}
	}

	@Test
	void plansRangePartitionsWithPostgresDdl() {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("public");
		Table table = new Table("events");
		table.getColumns().add(new Column("created_at").setDataType(DataType.DATE));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created_at"));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 1, null, null);
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(new AuroraPostgres16(), null, Instant.parse("2026-12-05T00:00:00Z")));

		assertEquals(PartitionPolicyResult.Status.CHANGES, result.results().getFirst().status());
		assertEquals(2, result.results().getFirst().plan().creates().size());
		String sql = result.results().getFirst().plan().creates().getFirst().sql().getFirst().getSqlText();
		assertTrue(sql.contains("CREATE TABLE public.events_p202612 PARTITION OF public.events"), sql);
	}
}
