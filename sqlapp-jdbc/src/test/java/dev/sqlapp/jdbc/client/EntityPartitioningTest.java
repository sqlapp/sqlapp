/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class EntityPartitioningTest {
    @DbTable(value = "events", schema = "public")
    @DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo", ahead = 3, retention = 12, start = "2026-01-01")
    record Event(@DbId long id, @DbId @DbColumn(value = "event_time", scale = 6) LocalDateTime createdAt) {}

    @DbPartitioning(property = "missing", timeZone = "UTC")
    record Missing(long id) {}

    @DbPartitioning(property = "id", timeZone = "UTC")
    record Numeric(long id) {}

    @DbPartitioning(property = "createdAt", timeZone = "invalid")
    record BadZone(@DbColumn(scale = 6) LocalDateTime createdAt) {}

    @Test void resolvesMappedPropertyAndCalendarWithoutExecutingDdl() {
        var result = SchemaDeclaration.builder().declare(Event.class).build().compile();
        var policy = result.partitionPolicies().getFirst();
        assertEquals("public.events", policy.id());
        assertEquals("event_time", policy.partitionBy());
        assertEquals(3, policy.ahead());
        assertEquals(12, policy.retention());
        assertEquals(LocalDateTime.of(2026, 1, 1, 0, 0), policy.start());
        assertNull(policy.expiry());
        assertNull(policy.subpartitionBy());
        assertEquals(result.partitionPolicies(), result.partitionPolicies());
    }

    @DbPartitioning(property = "createdAt", timeZone = "UTC", ahead = -1)
    record NegativeAhead(@DbColumn(scale = 6) LocalDateTime createdAt) {}

    @DbPartitioning(property = "createdAt", timeZone = "UTC", start = "bad-date")
    record BadStart(@DbColumn(scale = 6) LocalDateTime createdAt) {}

    @DbPartitioning(property = "day", timeZone = "UTC", interval = dev.sqlapp.data.db.maintenance.partition.PartitionInterval.Unit.HOUR)
    record HourDate(java.time.LocalDate day) {}

    private static dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult initializationPlan(Class<?>... types) {
        return initializationPlan("PostgreSQL", 17, 0, types);
    }

    private static dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult initializationPlan(
            String product, int major, int minor, Class<?>... types) {
        var result = SchemaDeclaration.builder().declare(types).database(product, major, minor).build().compile();
        var dialect = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(product, major, minor);
        var options = new dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions(dialect,
            new dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment(product, major + "." + minor,
                dev.sqlapp.data.db.maintenance.partition.IdentifierLimit.characters(63)),
            java.time.Instant.parse("2026-06-15T00:00:00Z"), null, null,
            table -> dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.EmptyTableCheck.ofEmpty());
        var plan = dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance.plan(
            (dev.sqlapp.data.schemas.Catalog) result.candidate(), result.partitionPolicies(), options).results().getFirst();
        assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult.Status.CHANGES,
            plan.status(), () -> plan.issues().toString());
        return plan;
    }

    @Test void declaredPolicyPlansPartitionInitializationWithoutDatabase() {
        var plan = initializationPlan(Event.class);
        assertTrue(plan.plan().initialization().sql().stream()
            .anyMatch(sql -> sql.getSqlText().contains("PARTITION BY RANGE (event_time)")));
    }

    @DbTable(value = "events", schema = "public")
    @DbPartitioning(property = "createdAt", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
    record SubpartitionedEvent(@DbId long id,
        @DbId @DbColumn(value = "event_time", scale = 6) LocalDateTime createdAt,
        @DbId @DbColumn("tenant_key") int tenantId) {}

    @Test void resolvesHashPropertyAndPlansHashLeaves() {
        var result = SchemaDeclaration.builder().declare(SubpartitionedEvent.class).build().compile();
        var subpartition = result.partitionPolicies().getFirst().subpartitionBy();
        assertEquals("tenant_key", subpartition.column());
        assertEquals(4, subpartition.count());
        assertEquals(dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH, subpartition.type());
        var plan = initializationPlan(SubpartitionedEvent.class);
        var sql = plan.plan().initialization().sql().stream().map(operation -> operation.getSqlText()).toList();
        assertTrue(sql.stream().anyMatch(text -> text.contains("PARTITION BY HASH (tenant_key)")), sql::toString);
        assertTrue(sql.stream().anyMatch(text -> text.contains("MODULUS 4, REMAINDER 3")), sql::toString);
    }

    @DbTable(value = "events", schema = "public")
    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
    record TextSubpartitionedEvent(@DbId long id, @DbId java.time.LocalDate day,
        @DbId @DbColumn(value = "TenantKey", length = 36) String tenantId) {}

    @Test void logicalHashPolicyUsesKeyForMysqlTextColumnsAndHashForPostgresAndOracle() {
        var policy = SchemaDeclaration.builder().declare(TextSubpartitionedEvent.class).build().compile()
            .partitionPolicies().getFirst();
        assertEquals(dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH, policy.subpartitionBy().type());
        assertEquals("TenantKey", policy.subpartitionBy().column());
        var mysql = initializationPlan("MySQL", 8, 0, TextSubpartitionedEvent.class);
        assertTrue(mysql.plan().initialization().sql().stream().anyMatch(operation ->
            operation.getSqlText().contains("SUBPARTITION BY KEY (`TenantKey`) SUBPARTITIONS 4")));
        var postgres = initializationPlan(TextSubpartitionedEvent.class);
        assertTrue(postgres.plan().initialization().sql().stream().anyMatch(operation ->
            operation.getSqlText().contains("PARTITION BY HASH (\"TenantKey\")")));
        var oracle = initializationPlan("Oracle", 19, 0, TextSubpartitionedEvent.class);
        assertTrue(oracle.plan().initialization().sql().stream().anyMatch(operation ->
            operation.getSqlText().contains("SUBPARTITION BY HASH (\"TenantKey\") SUBPARTITIONS 4")));
    }

    @DbTable(value = "tenants", schema = "public")
    record Tenant(@DbId int id) {}

    @DbTable(value = "events", schema = "public")
    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
    @DbForeignKey(name = "fk_event_tenant", properties = "tenantId", references = Tenant.class)
    record EventWithForeignKey(@DbId long id, @DbId java.time.LocalDate day, @DbId int tenantId) {}

    @DbTable(value = "events", schema = "public")
    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 4))
    @DbForeignKey(name = "fk_event_tenant", properties = "tenantId", references = Tenant.class, virtual = true)
    record EventWithVirtualForeignKey(@DbId long id, @DbId java.time.LocalDate day, @DbId int tenantId) {}

    @Test void postgresInitializationRestoresPhysicalForeignKeyBeforeDroppingOldTable() {
        var plan = initializationPlan(Tenant.class, EventWithForeignKey.class);
        var sql = plan.plan().initialization().sql().stream().map(operation -> operation.getSqlText()).toList();
        int foreignKey = java.util.stream.IntStream.range(0, sql.size())
            .filter(i -> sql.get(i).contains("ADD CONSTRAINT fk_event_tenant")
                && sql.get(i).contains("REFERENCES public.tenants")).findFirst().orElse(-1);
        int drop = java.util.stream.IntStream.range(0, sql.size())
            .filter(i -> sql.get(i).startsWith("DROP TABLE public.events_sqlapp_init_old")).findFirst().orElse(-1);
        assertTrue(foreignKey >= 0 && drop > foreignKey, sql::toString);
    }

    @Test void postgresInitializationDoesNotMaterializeVirtualForeignKey() {
        var plan = initializationPlan(Tenant.class, EventWithVirtualForeignKey.class);
        var sql = plan.plan().initialization().sql().stream().map(operation -> operation.getSqlText()).toList();
        assertFalse(sql.stream().anyMatch(text -> text.contains("FOREIGN KEY")), sql::toString);
        assertFalse(sql.stream().anyMatch(text -> text.contains("CONSTRAINT fk_event_tenant")), sql::toString);
    }

    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "missing", count = 4))
    record MissingSubproperty(java.time.LocalDate day) {}

    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId"))
    record MissingCount(java.time.LocalDate day, int tenantId) {}

    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(count = 4))
    record MissingSubkey(java.time.LocalDate day) {}

    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "day", count = 4))
    record SameKey(java.time.LocalDate day) {}

    @DbPartitioning(property = "day", timeZone = "UTC",
        subpartitionBy = @DbSubpartitioning(property = "tenantId", count = 1))
    record InvalidCount(java.time.LocalDate day, int tenantId) {}

    @Test void rejectsInvalidDeclarationsAtCompileTime() {
        for (var type : new Class<?>[] {Missing.class, Numeric.class, BadZone.class, NegativeAhead.class, BadStart.class, HourDate.class, MissingSubproperty.class, MissingCount.class, MissingSubkey.class, SameKey.class, InvalidCount.class}) {
            var error = assertThrows(SchemaDeclarationException.class,
                () -> SchemaDeclaration.builder().declare(type).build().compile());
            assertTrue(error.getMessage().contains("@DbPartitioning"), error.getMessage());
        }
    }
}
