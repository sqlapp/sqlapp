package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApprovedPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionApprovedPlan.ApprovedParent;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanReport;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanTargets;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.command.exceptions.CommandException;

class ApprovedPlanFileTest {

	private static final DatabaseIdentity IDENTITY = new DatabaseIdentity("7300000000000000001", "16384", "app");

	private static PartitionMaintenanceResult plan() {
		Table parent = new Table("events");
		parent.setSchemaName("public");
		parent.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE));
		parent.toPartitioning();
		parent.getPartitioning().setPartitioningType("RANGE");
		parent.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created_at"));
		Catalog catalog = new Catalog();
		Schema schema = new Schema("public");
		schema.getTables().add(parent);
		catalog.getSchemas().add(schema);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), 1, 12, null);
		return PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DialectHolder.postgreSQL170,
						new PartitionEnvironment("PostgreSQL", "18.4",
								IdentifierLimit.bytes(63, StandardCharsets.UTF_8)),
						Instant.parse("2026-12-05T01:00:00Z")));
	}

	@Test
	void readsBackTheApprovedPartsOfAPlan() {
		PartitionMaintenanceResult result = plan();
		TableIdentity parent = new TableIdentity(4294967295L, "public", "events");
		String json = PartitionPlanReport.toJson(result,
				new PartitionPlanTargets(IDENTITY, Map.of("events-monthly", parent)));
		PartitionApprovedPlan approved = ApprovedPlanFile.read(json);
		assertEquals(IDENTITY, approved.identity());
		PartitionPolicyResult policyResult = result.results().getFirst();
		ApprovedParent approvedParent = approved.parent("events-monthly");
		assertEquals(parent, approvedParent.parent());
		assertEquals(policyResult.policyFingerprint(), approvedParent.policyFingerprint());
		assertEquals(policyResult.stateFingerprint(), approvedParent.stateFingerprint());
		assertEquals(PartitionApprovedPlan.operations(policyResult.plan()), approvedParent.operations());
		assertEquals(2, approvedParent.operations().size());
		assertEquals("2026-12-01T00:00+09:00", approvedParent.operations().getFirst().lower());
	}

	@Test
	void refusesAPlanThatDoesNotIdentifyItsDatabase() {
		String json = PartitionPlanReport.toJson(plan(),
				new PartitionPlanTargets(new DatabaseIdentity(null, "16384", "app"), Map.of()));
		CommandException e = assertThrows(CommandException.class, () -> ApprovedPlanFile.read(json));
		assertTrue(e.getMessage().contains("does not identify its database"), e.getMessage());
	}

	@Test
	void refusesOtherFiles() {
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("{\"formatVersion\": 2}"));
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("not json"));
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("[]"));
	}

	@Test
	void roundTripsInitializeTableOperationInApprovedPlan() {
		Table plain = new Table("events");
		plain.setSchemaName("shop");
		plain.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		plain.getColumns().add(new Column("created_at").setDataType(DataType.DATETIME).setDataTypeName("datetime")
				.setNotNull(true));
		plain.getColumns().add(new Column("tenant_id").setDataType(DataType.INT).setDataTypeName("int")
				.setNotNull(true));
		plain.getConstraints().add(new dev.sqlapp.data.schemas.UniqueConstraint("PRIMARY", true,
				plain.getColumns().get("id"), plain.getColumns().get("created_at"),
				plain.getColumns().get("tenant_id")));
		Catalog catalog = new Catalog();
		Schema schema = new Schema("shop");
		schema.getTables().add(plain);
		catalog.getSchemas().add(schema);
		PartitionPolicy policy = new PartitionPolicy("events-init", "shop", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), 1, null, null, null, null, null, null, "created_at",
				java.time.LocalDateTime.of(2026, 5, 1, 0, 0),
				new dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy(
						dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		var mysql = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("mysql", 8, 0, 36);
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(mysql,
						new PartitionEnvironment("MySQL", "8.0.36", IdentifierLimit.characters(64)),
						Instant.parse("2026-06-15T00:00:00Z"), null, null,
						t -> dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.EmptyTableCheck.ofEmpty()));
		TableIdentity parent = new TableIdentity(0, "shop", "events");
		String json = PartitionPlanReport.toJson(result,
				new PartitionPlanTargets(IDENTITY, Map.of("events-init", parent)));
		PartitionApprovedPlan approved = ApprovedPlanFile.read(json);
		PartitionPolicyResult policyResult = result.results().getFirst();
		ApprovedParent approvedParent = approved.parent("events-init");
		assertEquals(policyResult.policyFingerprint(), approvedParent.policyFingerprint());
		assertEquals(policyResult.stateFingerprint(), approvedParent.stateFingerprint());
		assertEquals(PartitionApprovedPlan.operations(policyResult.plan()), approvedParent.operations());
		assertEquals(1, approvedParent.operations().size());
		assertEquals(PartitionApprovedPlan.Operation.INITIALIZE_TABLE,
				approvedParent.operations().getFirst().operation());
	}
}
