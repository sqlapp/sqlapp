/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.maintenance.InformixIndexMaintenanceSupport.Space;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class InformixIndexMaintenanceSupportTest {
	private static final TableIdentity TABLE = new TableIdentity(100, "o", "t");

	@Test
	void keyLengths() {
		assertEquals(4, InformixIndexMaintenanceSupport.keyLength(262, 4, 0));
		assertEquals(8, InformixIndexMaintenanceSupport.keyLength(309, 8, 0));
		assertEquals(21, InformixIndexMaintenanceSupport.keyLength(13, 1300, 0));
		assertEquals(10, InformixIndexMaintenanceSupport.keyLength(5, 4098, 0));
		assertEquals(9, InformixIndexMaintenanceSupport.keyLength(10, 3594, 0));
		assertEquals(103, InformixIndexMaintenanceSupport.keyLength(40, 100, 1));
		assertEquals(0, InformixIndexMaintenanceSupport.keyLength(40, 100, 7));
		var lengths = Map.of(List.of(100L, 1L), 2, List.of(100L, 5L), 10, List.of(100L, 6L), 0);
		assertEquals(12, InformixIndexMaintenanceSupport.keyLength(100, "1 [1], -5 [1] ", lengths));
		assertEquals(0, InformixIndexMaintenanceSupport.keyLength(100, "1 [1], 6 [1]", lengths));
		assertEquals(0, InformixIndexMaintenanceSupport.keyLength(100, "<561>(1) [1]", lengths));
	}

	@Test
	void fragmentationFromLiveServerNumbers() {
		// an INTEGER index before and after the repack
		var full = InformixIndexMaintenanceSupport.space(625, 2048, 0x802);
		var packed = InformixIndexMaintenanceSupport.space(62, 2048, 0x802);
		assertEquals(74.8, InformixIndexMaintenanceSupport.density(72704, 4, full), 0.1);
		assertEquals(9.4, InformixIndexMaintenanceSupport.density(9088, 4, full), 0.1);
		assertEquals(94.3, InformixIndexMaintenanceSupport.density(9088, 4, packed), 0.1);
		// Informix 15 has longer entries
		assertEquals(94.1, InformixIndexMaintenanceSupport.density(18010, 4,
				InformixIndexMaintenanceSupport.space(161, 2048, 0x400000802L)), 0.1);
		assertEquals(Action.REBUILD, decide(9088L, full).action());
		assertEquals(Action.NONE, decide(72704L, full).action());
		assertEquals(Action.EXCLUDED, decide(null, full).action());
	}

	@Test
	void statementsAndDialect() {
		var support = new InformixIndexMaintenanceSupport();
		assertEquals("EXECUTE FUNCTION sysadmin:task('index repack shrink', 'i''x', DBINFO('dbname'), 'own')",
				support.rebuild(decide(support, 9088L, InformixIndexMaintenanceSupport.space(625, 2048, 0x802)), null, 0));
		assertEquals(IndexKind.OTHER, InformixIndexMaintenanceSupport.kind(3, "D", "1 [1]"));
		assertEquals(IndexKind.CLUSTERED, InformixIndexMaintenanceSupport.kind(1, "C", "1 [1]"));
		assertEquals(IndexKind.OTHER, InformixIndexMaintenanceSupport.kind(1, "D", "<561>(1) [1]"));
		assertNull(support.policyProblem(new IndexPolicy("p")));
		assertNotNull(support.policyProblem(new IndexPolicy("p", null, null, 1, 10, 30, null,
				new IndexPolicy.Rebuild(IndexPolicy.Online.OFF, null, null, null, false, null), null)));
		assertInstanceOf(InformixIndexMaintenanceSupport.class, DialectResolver.getInstance()
				.getDialect("Informix Dynamic Server", 14, 10).createIndexMaintenanceSupport());
	}

	private static IndexPlanItem decide(Long rows, Space space) {
		return decide(new InformixIndexMaintenanceSupport(), rows, space);
	}

	private static IndexPlanItem decide(InformixIndexMaintenanceSupport support, Long rows, Space space) {
		return IndexPlanner.decide(
				new IndexPolicy("p", null, null, 1, 10, 30, null, null, null),
				InformixIndexMaintenanceSupport.environment(14),
				support.measurement(TABLE, "i'x", "own", 1, IndexKind.NONCLUSTERED, false, 4, rows, space));
	}
}
