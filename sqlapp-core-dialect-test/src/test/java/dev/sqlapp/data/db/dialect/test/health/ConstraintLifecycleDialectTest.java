package dev.sqlapp.data.db.dialect.test.health;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class ConstraintLifecycleDialectTest {
	@Test
	void compatibleProductsDoNotSilentlyInheritMySqlNonEnforcedChecks() {
		Table table = new Table("items");
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setEnforced(false));
		for (Dialect dialect : List.of(new AuroraMySql80(), new OceanBaseMySql43(), new TiDb75(),
				DialectResolver.getInstance().getDialect("MariaDB", 10, 11, null))) {
			assertFalse(dialect.supportsNonEnforcedConstraint(table.getConstraints().get("ck")), dialect.getClass().getName());
			assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE), dialect.getClass().getName());
		}
	}
}
