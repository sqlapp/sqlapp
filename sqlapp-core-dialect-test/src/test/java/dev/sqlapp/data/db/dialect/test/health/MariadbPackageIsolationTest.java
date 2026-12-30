package dev.sqlapp.data.db.dialect.test.health;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
class MariadbPackageIsolationTest {
	@Test void onlyMariaDbEnablesPackagesInMySqlFamily() {
		for(var dialect:java.util.List.of(new dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80(),new dev.sqlapp.data.db.dialect.tidb.TiDb75(),new dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43(),DialectResolver.getInstance().getDialect("MySQL",8,4,0))) {
			assertNull(dialect.getCatalogReader().getSchemaReader().getPackageReader(),dialect.getProductName());
		}
		assertNotNull(DialectResolver.getInstance().getDialect("MariaDB",10,3,5).getCatalogReader().getSchemaReader().getPackageReader());
	}
}
