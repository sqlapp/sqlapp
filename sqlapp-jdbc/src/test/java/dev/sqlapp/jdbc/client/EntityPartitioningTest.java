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

    private static dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult initializationPlan(Class<?> type) {
        var result = SchemaDeclaration.builder().declare(type).database("PostgreSQL", 17, 0).build().compile();
        var dialect = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0);
        var options = new dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions(dialect,
            new dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment("PostgreSQL", "17",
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
