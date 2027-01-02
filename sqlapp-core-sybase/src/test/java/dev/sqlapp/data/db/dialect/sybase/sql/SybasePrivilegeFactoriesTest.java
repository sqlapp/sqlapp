/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

class SybasePrivilegeFactoriesTest {
	private final SqlFactoryRegistry registry = DialectResolver.getInstance()
			.getDialect("Adaptive Server Enterprise", 16, 0, 0).createSqlFactoryRegistry();

	@Test
	void objects() {
		var value = new ObjectPrivilege();
		value.setSchemaName("dbo");
		value.setObjectName("my ]t");
		value.setPrivilege("select");
		value.setGranteeName("u1");
		value.setGrantorName("dbo");
		value.setGrantable(true);
		assertEquals("GRANT SELECT ON [dbo].[my ]]t] TO [u1] WITH GRANT OPTION", sql(value, SqlType.GRANT));
		assertEquals("REVOKE SELECT ON [dbo].[my ]]t] FROM [u1]", sql(value, SqlType.REVOKE));
		value.setGrantorName("u2");
		value.setGrantable(false);
		assertEquals("GRANT SELECT ON [dbo].[my ]]t] TO [u1] GRANTED BY [u2]", sql(value, SqlType.GRANT));
		value.setGranteeName("PUBLIC");
		assertEquals("GRANT SELECT ON [dbo].[my ]]t] TO public GRANTED BY [u2]", sql(value, SqlType.GRANT));
		value.setGrantable(true);
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setGrantable(false);
		value.setState(PrivilegeState.Deny);
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setState(PrivilegeState.Grant);
		value.getSpecifics().put("PREDICATE", "p");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.getSpecifics().clear();
		value.setPrivilege("ACTION 999");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
	}

	@Test
	void columnsAndRoutines() {
		var column = new ColumnPrivilege();
		column.setSchemaName("dbo");
		column.setObjectName("t");
		column.setColumnName("a b");
		column.setPrivilege("UPDATE");
		column.setGranteeName("u1");
		assertEquals("GRANT UPDATE ON [dbo].[t] ([a b]) TO [u1]", sql(column, SqlType.GRANT));
		column.setState(PrivilegeState.Revoke);
		assertEquals("REVOKE UPDATE ON [dbo].[t] ([a b]) FROM [u1]", sql(column, SqlType.GRANT));
		column.setPrivilege("INSERT");
		assertThrows(IllegalArgumentException.class, () -> sql(column, SqlType.GRANT));
		var routine = new RoutinePrivilege();
		routine.setSchemaName("dbo");
		routine.setObjectName("p");
		routine.setPrivilege("EXECUTE");
		routine.setGranteeName("public");
		assertEquals("GRANT EXECUTE ON [dbo].[p] TO public", sql(routine, SqlType.GRANT));
		assertEquals("REVOKE EXECUTE ON [dbo].[p] FROM public", sql(routine, SqlType.REVOKE));
	}

	private String sql(DbObject<?> value, SqlType type) {
		return registry.createSqlRequired(value, type).getFirst().getSqlText();
	}
}
