package dev.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class OracleConstraintLifecycleTest {
	private Table table(Boolean enforced, Boolean validated) {
		Table table = new Table("ITEMS");
		table.getConstraints().add(new CheckConstraint("CK", "ID > 0").setEnforced(enforced).setValidated(validated));
		return table;
	}

	private String sql(Table before, Table after) {
		SqlFactory<Table> factory = DialectHolder.oracle23aiDialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER);
		return factory.createDiffSql(before.diff(after)).stream().map(o -> o.getSqlText()).collect(java.util.stream.Collectors.joining(";\n"));
	}

	@Test
	void allFourStatesAndSingleAxisRequestsPreserveTheOtherAxis() {
		for (Boolean enforced : new Boolean[] { true, false }) {
			for (Boolean validated : new Boolean[] { true, false }) {
				Table before = table(!enforced, !validated);
				String sql = sql(before, table(enforced, validated));
				assertTrue(sql.contains("MODIFY CONSTRAINT CK " + (enforced ? "ENABLE" : "DISABLE") + " " + (validated ? "VALIDATE" : "NOVALIDATE")), sql);
				assertFalse(sql.contains("DROP"), sql);
				sql = sql(table(enforced, !validated), table(null, validated));
				assertTrue(sql.contains((enforced ? "ENABLE" : "DISABLE") + " " + (validated ? "VALIDATE" : "NOVALIDATE")), sql);
			}
		}
		assertEquals("", sql(table(true, true), table(null, null)));
	}
}
