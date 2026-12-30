package dev.sqlapp.data.db.dialect.mariadb.maintenance;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.index.*;

class MariadbIndexMaintenanceSupportTest {
	@Test void versionBoundaryAndPolicy() {
		assertNull(DialectResolver.getInstance().getDialect("MariaDB",10,3,0).createIndexMaintenanceSupport());
		for (int[] v : List.of(new int[]{10,5},new int[]{10,6},new int[]{11,8},new int[]{12,1})) {
			var support=DialectResolver.getInstance().getDialect("MariaDB",v[0],v[1],0).createIndexMaintenanceSupport();
			assertInstanceOf(MariadbIndexMaintenanceSupport.class,support);
			assertNotNull(support.policyProblem(new IndexPolicy("p")));
			assertNull(support.policyProblem(new IndexPolicy("p",List.of("app.t"),IndexPolicy.Strategy.REBUILD)));
		}
	}
	@Test void wholeTableSqlIsExplicitAboutAlgorithmAndLocks() {
		var support=new MariadbIndexMaintenanceSupport();
		var m=new IndexMeasurement("a`日本語","t`x",12,null,0,IndexMeasurement.IndexKind.TABLE,1,1,false,0,0,null,1,false,false,false,false,false,false,null,null);
		var online=new IndexPlanItem(m,IndexPlanItem.Action.REBUILD,true,false,null,"explicit",List.of());
		assertEquals("ALTER TABLE `a``日本語`.`t``x` FORCE, ALGORITHM=INPLACE, LOCK=NONE",support.rebuild(online,IndexPolicy.Rebuild.DEFAULT,1));
		var offline=new IndexPlanItem(m,IndexPlanItem.Action.REBUILD,false,false,null,"explicit",List.of());
		assertTrue(support.rebuild(offline,IndexPolicy.Rebuild.DEFAULT,1).endsWith("LOCK=EXCLUSIVE"));
		assertEquals("a@0060@65e5@672c@8a9e",MariadbIndexMaintenanceSupport.encoded("a`日本語"));
		assertThrows(UnsupportedOperationException.class,()->support.reorganize(m));
		assertThrows(UnsupportedOperationException.class,()->support.resume(m,1));
		assertThrows(UnsupportedOperationException.class,()->support.abort(m));
	}
}
