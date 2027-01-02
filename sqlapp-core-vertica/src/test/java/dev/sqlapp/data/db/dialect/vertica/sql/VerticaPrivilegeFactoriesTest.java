/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

class VerticaPrivilegeFactoriesTest {
	private final SqlFactoryRegistry registry = DialectResolver.getInstance()
			.getDialect("Vertica Database", 25, 1, 0).createSqlFactoryRegistry();

	@Test
	void objects() {
		var value = new ObjectPrivilege();
		value.setSchemaName("My S");
		value.setObjectName("t\"1");
		value.setPrivilege("select");
		value.setGranteeName("u 1");
		value.setGrantable(true);
		assertEquals("GRANT SELECT ON \"My S\".\"t\"\"1\" TO \"u 1\" WITH GRANT OPTION", sql(value, SqlType.GRANT));
		assertEquals("REVOKE SELECT ON \"My S\".\"t\"\"1\" FROM \"u 1\"", sql(value, SqlType.REVOKE));
		value.setGranteeName("public");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setGrantable(false);
		value.getSpecifics().put("object_type", "SEQUENCE");
		assertEquals("GRANT SELECT ON SEQUENCE \"My S\".\"t\"\"1\" TO PUBLIC", sql(value, SqlType.GRANT));
		value.getSpecifics().put("object_type", "RESOURCEPOOL");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setPrivilege("USAGE");
		assertEquals("GRANT USAGE ON RESOURCE POOL \"t\"\"1\" TO PUBLIC", sql(value, SqlType.GRANT));
		value.getSpecifics().put("object_type", "SCHEMA");
		assertEquals("GRANT USAGE ON SCHEMA \"t\"\"1\" TO PUBLIC", sql(value, SqlType.GRANT));
		value.getSpecifics().put("object_type", "CLIENTAUTHENTICATION");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.getSpecifics().clear();
		value.setPrivilege("SELECT");
		value.setState(PrivilegeState.Revoke);
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
	}

	@Test
	void routines() {
		var value = new RoutinePrivilege();
		value.setSchemaName("s");
		value.setObjectName("f");
		value.setPrivilege("EXECUTE");
		value.setGranteeName("r1");
		// Overloads make the bare name ambiguous
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setSpecificName("f(x INT, \"y;\" NUMERIC(10, 2))");
		assertEquals("GRANT EXECUTE ON FUNCTION \"s\".\"f\"(x INT, \"y;\" NUMERIC(10, 2)) TO \"r1\"",
				sql(value, SqlType.GRANT));
		value.setSpecificName("f(INT) TO x; DROP TABLE t; --)");
		assertThrows(IllegalArgumentException.class, () -> sql(value, SqlType.GRANT));
		value.setSpecificName("f(Any)");
		value.getSpecifics().put("PROCEDURE_TYPE", "User Defined Transform");
		assertEquals("GRANT EXECUTE ON TRANSFORM FUNCTION \"s\".\"f\"() TO \"r1\"", sql(value, SqlType.GRANT));
		value.setSpecificName("f()");
		value.getSpecifics().put("PROCEDURE_TYPE", "Stored Procedure");
		assertEquals("REVOKE EXECUTE ON PROCEDURE \"s\".\"f\"() FROM \"r1\"", sql(value, SqlType.REVOKE));
	}

	private String sql(DbObject<?> value, SqlType type) {
		return registry.createSqlRequired(value, type).getFirst().getSqlText();
	}
}
