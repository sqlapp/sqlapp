package dev.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.mysql.*;
import dev.sqlapp.data.db.dialect.mysql.resolver.MySqlDialectResolver;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.*;

class MySqlConstraintLifecycleTest {
	@Test
	void checkEnforcementBeginsAt8016AndRetainsTheTinyIntMappingVariants() {
		var resolver = new MySqlDialectResolver();
		for (int revision : new int[] { 15, 16, 18, 19 }) {
			var dialect = resolver.getDialect(8, 0, revision);
			assertEquals(revision >= 16, dialect instanceof MySql8016);
			Table table = new Table("items");
			table.getColumns().add(new Column("id").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			CheckConstraint check = new CheckConstraint("ck", "id > 0").setEnforced(false);
			table.getConstraints().add(check);
			var registry = dialect.createSqlFactoryRegistry();
			if (revision < 16) {
				assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
				continue;
			}
			assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("NOT ENFORCED"));
			Table target = table.clone();
			target.getConstraints().get("ck").setEnforced(true);
			SqlFactory<Table> factory = registry.getSqlFactory(target, SqlType.ALTER);
			String sql = factory.createDiffSql(table.diff(target)).getFirst().getSqlText();
			assertTrue(sql.contains("ALTER CHECK ck ENFORCED"), sql);
			assertFalse(sql.contains("DROP"), sql);
			var numeric = DialectHolder.getDialect(dialect, MySqlTinyInt1Mapping.NUMERIC);
			assertEquals(dialect.getClass(), numeric.getClass());
			assertEquals(MySqlTinyInt1Mapping.NUMERIC, numeric.getTinyInt1Mapping());
		}
	}
}
