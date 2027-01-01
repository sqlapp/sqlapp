package dev.sqlapp.data.db.dialect.mysql.maintenance;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.index.*;

class MySqlIndexMaintenanceSupportTest {
	@Test void versionBoundaryAndPolicy() {
		assertNull(DialectResolver.getInstance().getDialect("MySQL",5,6,5).createIndexMaintenanceSupport());
		for (int[] v : List.of(new int[]{5,7},new int[]{8,0},new int[]{8,4},new int[]{9,0})) {
			var dialect=DialectResolver.getInstance().getDialect("MySQL",v[0],v[1],0);
			var support=dialect.createIndexMaintenanceSupport();
			assertInstanceOf(MySqlIndexMaintenanceSupport.class,support);
			assertEquals(v[0] >= 8 ? "information_schema.INNODB_TABLES" : "information_schema.INNODB_SYS_TABLES",
					((MySqlIndexMaintenanceSupport)support).tableCatalog());
			assertNotNull(dialect.createMaintenanceSessionSupport());
			if(v[0]==5) assertInstanceOf(MySql57IndexMaintenanceSessionSupport.class,dialect.createMaintenanceSessionSupport());
			assertNotNull(support.policyProblem(new IndexPolicy("p")));
			assertNull(support.policyProblem(new IndexPolicy("p",List.of("app.t"),IndexPolicy.Strategy.REBUILD)));
		}
	}

	@Test void wholeTableSqlIsExplicitAboutAlgorithmAndLocks() {
		var support=new MySqlIndexMaintenanceSupport();
		var m=new IndexMeasurement("a`日本語","t`x",12,null,0,IndexMeasurement.IndexKind.TABLE,1,1,false,0,0,null,1,false,false,false,false,false,false,null,null);
		var online=new IndexPlanItem(m,IndexPlanItem.Action.REBUILD,true,false,null,"explicit",List.of());
		assertEquals("ALTER TABLE `a``日本語`.`t``x` FORCE, ALGORITHM=INPLACE, LOCK=NONE",support.rebuild(online,IndexPolicy.Rebuild.DEFAULT,1));
		var offline=new IndexPlanItem(m,IndexPlanItem.Action.REBUILD,false,false,null,"explicit",List.of());
		assertTrue(support.rebuild(offline,IndexPolicy.Rebuild.DEFAULT,1).endsWith("LOCK=EXCLUSIVE"));
		assertEquals("a@0060@65e5@672c@8a9e",MySqlIndexMaintenanceSupport.encoded("a`日本語"));
		assertEquals("aux@@@",MySqlIndexMaintenanceSupport.encoded("aux"));
		assertEquals("aux",MySqlIndexMaintenanceSupport.decoded("aux@@@"));
		assertEquals("a@b",MySqlIndexMaintenanceSupport.decoded("a@0040b"));
		assertNotNull(support.policyProblem(new IndexPolicy("p",List.of("app.café"),IndexPolicy.Strategy.REBUILD)));
		assertThrows(UnsupportedOperationException.class,()->support.reorganize(m));
		assertThrows(UnsupportedOperationException.class,()->support.resume(m,1));
		assertThrows(UnsupportedOperationException.class,()->support.abort(m));
	}
}
