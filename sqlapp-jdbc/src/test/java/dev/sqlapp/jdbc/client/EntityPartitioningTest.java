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
        assertEquals(result.partitionPolicies(), result.partitionPolicies());
    }

    @DbPartitioning(property = "createdAt", timeZone = "UTC", ahead = -1)
    record NegativeAhead(@DbColumn(scale = 6) LocalDateTime createdAt) {}

    @DbPartitioning(property = "createdAt", timeZone = "UTC", start = "bad-date")
    record BadStart(@DbColumn(scale = 6) LocalDateTime createdAt) {}

    @DbPartitioning(property = "day", timeZone = "UTC", interval = dev.sqlapp.data.db.maintenance.partition.PartitionInterval.Unit.HOUR)
    record HourDate(java.time.LocalDate day) {}

    @Test void declaredPolicyPlansPartitionInitializationWithoutDatabase() {
        var result = SchemaDeclaration.builder().declare(Event.class).database("PostgreSQL", 17, 0).build().compile();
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
        assertTrue(plan.plan().initialization().sql().stream()
            .anyMatch(sql -> sql.getSqlText().contains("PARTITION BY RANGE (event_time)")));
    }

    @Test void rejectsInvalidDeclarationsAtCompileTime() {
        for (var type : new Class<?>[] {Missing.class, Numeric.class, BadZone.class, NegativeAhead.class, BadStart.class, HourDate.class}) {
            var error = assertThrows(SchemaDeclarationException.class,
                () -> SchemaDeclaration.builder().declare(type).build().compile());
            assertTrue(error.getMessage().contains("@DbPartitioning"), error.getMessage());
        }
    }
}
