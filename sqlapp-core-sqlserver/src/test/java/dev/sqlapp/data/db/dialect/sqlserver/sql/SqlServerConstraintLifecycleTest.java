package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class SqlServerConstraintLifecycleTest {
	private Table table(Boolean enforced, Boolean validated) {
		Table table = new Table("ITEMS");
		table.getConstraints().add(new CheckConstraint("CK", "ID > 0").setEnforced(enforced).setValidated(validated));
		return table;
	}

	private String sql(Table before, Table after) {
		SqlFactory<Table> factory = SqlServerDialectResolver.getInstance().getDialect(16, 0).createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER);
		return factory.createDiffSql(before.diff(after)).stream().map(o -> o.getSqlText()).collect(java.util.stream.Collectors.joining(";\n"));
	}

	@Test
	void coupledAxesAndOmissionsUseTheRequestedTransition() {
		assertEquals("", sql(table(true, true), table(null, null)));
		String sql = sql(table(true, true), table(false, null));
		assertTrue(sql.contains("NOCHECK CONSTRAINT CK"), sql);
		assertFalse(sql.contains("DROP"), sql);
		sql = sql(table(false, false), table(true, null));
		assertTrue(sql.contains("CHECK CONSTRAINT CK"), sql);
		assertFalse(sql.contains("WITH CHECK"), sql);
		sql = sql(table(true, null), table(null, true));
		assertTrue(sql.contains("WITH CHECK CHECK CONSTRAINT CK"), sql);
		sql = sql(table(true, true), table(null, false));
		assertTrue(sql.contains("NOCHECK CONSTRAINT CK"), sql);
		assertTrue(sql.endsWith("CHECK CONSTRAINT CK"), sql);
		assertThrows(IllegalArgumentException.class, () -> sql(table(true, true), table(false, true)));
		assertThrows(IllegalArgumentException.class, () -> sql(table(null, null), table(null, false)));
	}

	@Test
	void inlineCheckDefinitionChangePreservesOmittedDisabledAndUntrustedStates() throws Exception {
		Table before = table(true, true);
		before.getColumns().add(new Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT)
				.setCheckConstraint(new CheckConstraint("INLINE_CK", "ID > 0").setEnforced(false).setValidated(false)));
		Table after = before.clone();
		after.getColumns().get("ID").getCheckConstraint().setExpression("ID > 1").setEnforced(null).setValidated(null);
		String originalXml = before.asXml(), requestedXml = after.asXml();
		String sql = sql(before, after);
		assertTrue(sql.contains("WITH NOCHECK"), sql);
		assertTrue(sql.contains("NOCHECK CONSTRAINT INLINE_CK"), sql);
		assertTrue(sql.contains("ID > 1"), sql);
		assertEquals(originalXml, before.asXml());
		assertEquals(requestedXml, after.asXml());
	}
}
