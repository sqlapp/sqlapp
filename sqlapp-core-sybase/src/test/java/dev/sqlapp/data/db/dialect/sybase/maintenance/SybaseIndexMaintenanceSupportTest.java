/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.maintenance.SybaseIndexMaintenanceSupport.Row;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class SybaseIndexMaintenanceSupportTest {
	private static final TableIdentity TABLE = new TableIdentity(7, "dbo", "my ]t");

	@Test
	void fragmentationRespectsTheFillFactor() {
		assertEquals(0, SybaseIndexMaintenanceSupport.fragmentation(50, 0));
		assertEquals(60, SybaseIndexMaintenanceSupport.fragmentation(40, 0));
		assertEquals(0, SybaseIndexMaintenanceSupport.fragmentation(26, 30));
		assertEquals(60, SybaseIndexMaintenanceSupport.fragmentation(12, 30));
	}

	@Test
	void kinds() {
		assertEquals(IndexKind.OTHER, SybaseIndexMaintenanceSupport.kind("i", "allpages", 18, 0));
		assertEquals(IndexKind.OTHER, SybaseIndexMaintenanceSupport.kind("i]", "datarows", 0, 0));
		assertEquals(IndexKind.CLUSTERED, SybaseIndexMaintenanceSupport.kind("i", "datarows", 2, 512));
		assertEquals(IndexKind.NONCLUSTERED, SybaseIndexMaintenanceSupport.kind("i", "datapages", 2, 0));
	}

	@Test
	void plansAndGeneratesRebuilds() {
		var support = new SybaseIndexMaintenanceSupport();
		assertEquals("REORG REBUILD [dbo].[my ]]t] [i x]", support.rebuild(decide(support, 0.2, 1), null, 0));
		assertEquals("REORG REBUILD [dbo].[my ]]t] [i x] PARTITION [p 1]",
				support.rebuild(decide(support, 0.2, 2), null, 0));
		assertEquals(Action.NONE, decide(support, 0.7, 1).action());
		var hidden = decide(support, null, 1);
		assertEquals(Action.EXCLUDED, hidden.action());
		assertEquals(List.of("not measured"), hidden.reasons());
	}

	@Test
	void settingsAndDialect() {
		var support = new SybaseIndexMaintenanceSupport();
		assertNull(support.policyProblem(new IndexPolicy("p")));
		assertNotNull(support.policyProblem(new IndexPolicy("p", null, null, 1, 10, 30, null,
				new IndexPolicy.Rebuild(IndexPolicy.Online.OFF, null, null, null, false, null), null)));
		var resolver = DialectResolver.getInstance();
		assertInstanceOf(SybaseIndexMaintenanceSupport.class,
				resolver.getDialect("Adaptive Server Enterprise", 16, 0).createIndexMaintenanceSupport());
		assertNull(resolver.getDialect("Adaptive Server Enterprise", 15, 0).createIndexMaintenanceSupport());
		assertFalse(SybaseIndexMaintenanceSupport.environment(16).reorganize());
	}

	private static IndexPlanItem decide(SybaseIndexMaintenanceSupport support, Double utilization, int partitions) {
		return IndexPlanner.decide(new IndexPolicy("p"), SybaseIndexMaintenanceSupport.environment(16),
				support.measurement(new Row(TABLE, 2, "i x", IndexKind.NONCLUSTERED, 0, 99, "p 1", 5000, utilization),
						partitions));
	}
}
