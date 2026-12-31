/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Unit tests for PostgreSQL 11+ empty-table partition initialization, recreate/swap
 * DDL, {@code HASH} subpartitioning, leaf name length checks, and version gates.
 */
class PostgresPartitionInitializeTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static PartitionPlanOptions options(Dialect dialect, String version) {
		return new PartitionPlanOptions(dialect,
				new PartitionEnvironment("PostgreSQL", version, IdentifierLimit.bytes(63, StandardCharsets.UTF_8)), NOW,
				null, null, t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
	}

	private static Table plainEvents(boolean includeTenantInPk) {
		Table table = new Table("events");
		table.setSchemaName("public");
		Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		Column created = new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setNotNull(true);
		Column tenant = new Column("tenant_id").setDataType(DataType.VARCHAR).setLength(36).setNotNull(true);
		table.getColumns().add(id);
		table.getColumns().add(created);
		table.getColumns().add(tenant);
		UniqueConstraint pk = includeTenantInPk ? new UniqueConstraint("events_pkey", true, id, created, tenant)
				: new UniqueConstraint("events_pkey", true, id, created);
		table.getConstraints().add(pk);
		Index idx = new Index("ix_events_tenant");
		idx.getColumns().add(tenant);
		table.getIndexes().add(idx);
		return table;
	}

	private static Catalog catalog(Table... tables) {
		Catalog catalog = new Catalog("app");
		Schema schema = new Schema("public");
		for (Table t : tables) {
			schema.getTables().add(t);
		}
		catalog.getSchemas().add(schema);
		return catalog;
	}

	@Test
	void restoresOutgoingForeignKeyBeforeDroppingOriginalTable() {
		Table events = plainEvents(true);
		Table tenants = new Table("tenants");
		tenants.setSchemaName("public");
		tenants.getColumns().add(new Column("id").setDataType(DataType.VARCHAR).setLength(36));
		tenants.setPrimaryKey("tenants_pkey", tenants.getColumns().get("id"));
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_tenant", events.getColumns().get("tenant_id"),
				tenants.getColumns().get("id"));
		events.getConstraints().add(fk);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult result = PartitionMaintenance
				.plan(catalog(events, tenants), List.of(policy), options(DialectHolder.postgreSQL160, "16.4"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		List<String> sql = result.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		int foreignKey = -1;
		int drop = -1;
		for (int i = 0; i < sql.size(); i++) {
			if (sql.get(i).contains("ADD CONSTRAINT fk_tenant") && sql.get(i).contains("REFERENCES public.tenants")) {
				foreignKey = i;
			}
			if (sql.get(i).startsWith("DROP TABLE public.events_sqlapp_init_old")) {
				drop = i;
			}
		}
		assertTrue(foreignKey >= 0 && drop > foreignKey, sql::toString);
	}

	@Test
	void doesNotMaterializeVirtualOutgoingForeignKeyDuringInitialization() {
		Table events = plainEvents(true);
		Table tenants = new Table("tenants");
		tenants.setSchemaName("public");
		tenants.getColumns().add(new Column("id").setDataType(DataType.VARCHAR).setLength(36));
		tenants.setPrimaryKey("tenants_pkey", tenants.getColumns().get("id"));
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_logical_tenant", events.getColumns().get("tenant_id"),
				tenants.getColumns().get("id"));
		fk.setVirtual(true);
		events.getConstraints().add(fk);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult result = PartitionMaintenance
				.plan(catalog(events, tenants), List.of(policy), options(DialectHolder.postgreSQL160, "16.4"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		List<String> sql = result.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		assertFalse(sql.stream().anyMatch(text -> text.contains("fk_logical_tenant")), sql::toString);
		assertTrue(fk.isVirtual());
	}

	@Test
	void virtualIncomingForeignKeyDoesNotBlockInitialization() {
		Table events = plainEvents(true);
		Table child = new Table("event_refs");
		child.setSchemaName("public");
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_logical_events");
		fk.setRelatedTableSchemaName("public");
		fk.setRelatedTableName("events");
		fk.setVirtual(true);
		child.getConstraints().add(fk);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult result = PartitionMaintenance
				.plan(catalog(events, child), List.of(policy), options(DialectHolder.postgreSQL160, "16.4"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertNotNull(result.plan().initialization());
	}

	@Test
	void rejectsPostgres10AndSupportsPostgres11Plus() {
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null, null);
		PartitionPolicyResult pg10 = PartitionMaintenance
				.plan(catalog(plainEvents(false)), List.of(policy), options(DialectHolder.postgreSQL100, "10.23"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pg10.status());
		assertTrue(pg10.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION));

		PartitionPolicyResult pg11 = PartitionMaintenance
				.plan(catalog(plainEvents(false)), List.of(policy), options(DialectHolder.postgreSQL110, "11.22"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pg11.status(), () -> pg11.issues().toString());
		assertNotNull(pg11.plan().initialization());
		List<String> sqls = pg11.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		assertTrue(sqls.stream().anyMatch(s -> s.contains("RENAME TO") && s.contains("_sqlapp_init_old")),
				sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("RENAME CONSTRAINT events_pkey TO")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("ALTER INDEX public.ix_events_tenant RENAME TO")),
				sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("INCLUDING IDENTITY") && !s.contains("INCLUDING GENERATED")
				&& s.contains("PARTITION BY RANGE (created_at)")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.startsWith("DROP TABLE public.events_sqlapp_init_old")),
				sqls::toString);
	}

	@Test
	void generatesHashSubpartitionsAndChecks63ByteLeafNamesOnPg16() {
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", LocalDateTime.of(2026, 5, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult res = PartitionMaintenance
				.plan(catalog(plainEvents(true)), List.of(policy), options(DialectHolder.postgreSQL160, "16.4"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		List<String> sqls = res.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		assertTrue(sqls.stream().anyMatch(s -> s.contains("INCLUDING GENERATED")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("events_p202605") && s.contains("PARTITION BY HASH (tenant_id)")),
				sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("events_p202605_h0")
				&& s.contains("FOR VALUES WITH (MODULUS 4, REMAINDER 0)")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("events_p202607_h3")
				&& s.contains("FOR VALUES WITH (MODULUS 4, REMAINDER 3)")), sqls::toString);

		// Leaf name exceeding 63 bytes is rejected with NAME_TOO_LONG
		String longTemplate = "a".repeat(55) + "_{start:yyyyMM}";
		PartitionPolicy tooLong = new PartitionPolicy("events-long", "public", "events", PartitionInterval.MONTH, TOKYO,
				0, null, longTemplate, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult longRes = PartitionMaintenance
				.plan(catalog(plainEvents(true)), List.of(tooLong), options(DialectHolder.postgreSQL160, "16.4"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, longRes.status());
		assertTrue(longRes.issues().stream().anyMatch(i -> i.code() == Code.NAME_TOO_LONG),
				() -> longRes.issues().toString());
	}

	@Test
	void supportsAheadCreationAndVerifiesSubpartitionCountOnExistingTable() {
		Table parent = plainEvents(true);
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.Range);
		part.getPartitioningColumns().add("created_at");
		parent.setPartitioning(part);

		Table period = new Table("events_p202606");
		period.setSchemaName("public");
		period.setPartitionParent(parent, "'2026-06-01 00:00:00+09:00'", "'2026-07-01 00:00:00+09:00'");
		Partitioning sub = new Partitioning();
		sub.setPartitioningType(PartitioningType.Hash);
		sub.getPartitioningColumns().add("tenant_id");
		period.setPartitioning(sub);

		Table[] all = new Table[6];
		all[0] = parent;
		all[1] = period;
		for (int i = 0; i < 4; i++) {
			Table leaf = new Table("events_p202606_h" + i);
			leaf.setSchemaName("public");
			leaf.setPartitionParent(period, null, null);
			leaf.getSpecifics().put(dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
					"FOR VALUES WITH (modulus 4, remainder " + i + ")");
			all[2 + i] = leaf;
		}

		PartitionPolicy matching = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult ok = PartitionMaintenance
				.plan(catalog(all), List.of(matching), options(DialectHolder.postgreSQL160, "16.4")).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, ok.status(), () -> ok.issues().toString());
		assertEquals(1, ok.plan().creates().size());
		List<String> createSqls = ok.plan().creates().getFirst().sql().stream().map(SqlOperation::getSqlText).toList();
		assertEquals(5, createSqls.size(), createSqls::toString);
		assertTrue(createSqls.get(0).contains("PARTITION BY HASH (tenant_id)"), createSqls::toString);
		assertTrue(createSqls.get(4).contains("events_p202607_h3")
				&& createSqls.get(4).contains("MODULUS 4, REMAINDER 3"), createSqls::toString);

		// Mismatched bucket count fails with KEY_MISMATCH
		PartitionPolicy mismatch = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 8));
		PartitionPolicyResult bad = PartitionMaintenance
				.plan(catalog(all), List.of(mismatch), options(DialectHolder.postgreSQL160, "16.4")).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, bad.status());
		assertTrue(bad.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH), () -> bad.issues().toString());
	}

	@Test
	void blocksMissingPkColumnAndIncomingForeignKey() {
		Table events = plainEvents(false);
		Table child = new Table("event_items");
		child.setSchemaName("public");
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk_items_events");
		fk.setRelatedTableSchemaName("public");
		fk.setRelatedTableName("events");
		child.getConstraints().add(fk);

		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult res = PartitionMaintenance
				.plan(catalog(events, child), List.of(subPolicy), options(DialectHolder.postgreSQL110, "11.22"))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, res.status());
		assertNull(res.plan().initialization());
		assertTrue(res.issues().stream().anyMatch(i -> i.code() == Code.INITIALIZATION_BLOCKED
				&& i.message().contains("tenant_id")), () -> res.issues().toString());
		assertTrue(res.issues().stream().anyMatch(i -> i.code() == Code.INITIALIZATION_BLOCKED
				&& i.message().contains("PostgreSQL 12")), () -> res.issues().toString());
		assertFalse(res.issues().isEmpty());
	}

	@Test
	void plansDetachForExpiredSubpartitionedPeriodAndRejectsArchive() {
		Table parent = plainEvents(true);
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.Range);
		part.getPartitioningColumns().add("created_at");
		parent.setPartitioning(part);

		Table expiredPeriod = new Table("events_p202603");
		expiredPeriod.setSchemaName("public");
		expiredPeriod.setPartitionParent(parent, "'2026-03-01 00:00:00+09:00'", "'2026-04-01 00:00:00+09:00'");
		Partitioning subOld = new Partitioning();
		subOld.setPartitioningType(PartitioningType.Hash);
		subOld.getPartitioningColumns().add("tenant_id");
		expiredPeriod.setPartitioning(subOld);

		Table currentPeriod = new Table("events_p202606");
		currentPeriod.setSchemaName("public");
		currentPeriod.setPartitionParent(parent, "'2026-06-01 00:00:00+09:00'", "'2026-07-01 00:00:00+09:00'");
		Partitioning subCur = new Partitioning();
		subCur.setPartitioningType(PartitioningType.Hash);
		subCur.getPartitioningColumns().add("tenant_id");
		currentPeriod.setPartitioning(subCur);

		Table[] all = new Table[11];
		all[0] = parent;
		all[1] = expiredPeriod;
		all[2] = currentPeriod;
		for (int i = 0; i < 4; i++) {
			Table oldLeaf = new Table("events_p202603_h" + i);
			oldLeaf.setSchemaName("public");
			oldLeaf.setPartitionParent(expiredPeriod, null, null);
			oldLeaf.getSpecifics().put(dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
					"FOR VALUES WITH (modulus 4, remainder " + i + ")");
			all[3 + i] = oldLeaf;
			Table curLeaf = new Table("events_p202606_h" + i);
			curLeaf.setSchemaName("public");
			curLeaf.setPartitionParent(currentPeriod, null, null);
			curLeaf.getSpecifics().put(dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
					"FOR VALUES WITH (modulus 4, remainder " + i + ")");
			all[7 + i] = curLeaf;
		}

		// DETACH CONCURRENTLY with drop is planned for the expired subpartitioned period
		PartitionExpiry detachWithDrop = new PartitionExpiry(PartitionExpiry.Action.DETACH,
				PartitionExpiry.Mode.CONCURRENTLY, 1, false, null,
				new PartitionExpiry.Drop(java.time.Period.ofDays(7), 1));
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, detachWithDrop, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult res = PartitionMaintenance
				.plan(catalog(all), List.of(policy), options(DialectHolder.postgreSQL160, "16.4")).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		assertEquals(1, res.plan().expiries().size());
		assertEquals("events_p202603", res.plan().expiries().getFirst().name());
		assertEquals("ALTER TABLE public.events DETACH PARTITION public.events_p202603 CONCURRENTLY",
				res.plan().expiries().getFirst().sql().getFirst().getSqlText());

		// Archive on a subpartitioned table is rejected with UNSUPPORTED_OPERATION
		PartitionExpiry withArchive = new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1,
				false, new PartitionExpiry.Archive("archive", 1), null);
		PartitionPolicy archivePolicy = new PartitionPolicy("events-monthly", "public", "events",
				PartitionInterval.MONTH, TOKYO, 0, 2, null, withArchive, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult archRes = PartitionMaintenance
				.plan(catalog(all), List.of(archivePolicy), options(DialectHolder.postgreSQL160, "16.4")).results()
				.getFirst();
		assertTrue(archRes.issues().stream().anyMatch(
				i -> i.code() == Code.UNSUPPORTED_OPERATION && i.message().contains("SET SCHEMA")),
				() -> archRes.issues().toString());
		assertTrue(archRes.plan().expiries().isEmpty());

		// TableState semantics: detached partitioned table is droppable but not standalone (cannot archive)
		PartitionApplySupport.TableState detachedPart = new PartitionApplySupport.TableState(100L, "public",
				"events_p202603", false, false, false, true);
		assertFalse(detachedPart.isStandalone());
		assertTrue(detachedPart.isDroppable());
		PartitionApplySupport.TableState classicInherit = new PartitionApplySupport.TableState(101L, "public",
				"legacy_parent", true, false, true, false);
		assertFalse(classicInherit.isStandalone());
		assertFalse(classicInherit.isDroppable());
	}
}
