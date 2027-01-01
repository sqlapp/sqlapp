package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class SqlServerPermissionSqlTest {
	private static ObjectPrivilege object() {
		return new ObjectPrivilege().setSchemaName("sales].data").setObjectName("table].name")
				.setGranteeName("user]; DROP TABLE t;--").setPrivilege("SELECT");
	}
	private static ColumnPrivilege column() {
		return new ColumnPrivilege().setSchemaName("dbo").setObjectName("t").setColumnName("列]1").setGranteeName("app").setPrivilege("UPDATE");
	}
	private static String sql(AbstractDbObject<?> permission, int major, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry()
				.createSqlRequired(permission, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(ints = {9,10,11,12,13,14,15,16,17})
	void grantsAndRevokesFrom2005(int major) {
		assertEquals("GRANT SELECT ON OBJECT::[sales]].data].[table]].name] TO [user]]; DROP TABLE t;--]", sql(object(), major, SqlType.GRANT));
		assertEquals("REVOKE SELECT ON OBJECT::[sales]].data].[table]].name] FROM [user]]; DROP TABLE t;--]", sql(object(), major, SqlType.REVOKE));
		assertEquals("GRANT UPDATE ON OBJECT::[dbo].[t] ([列]]1]) TO [app]", sql(column(), major, SqlType.GRANT));
		assertEquals("REVOKE UPDATE ON OBJECT::[dbo].[t] ([列]]1]) FROM [app]", sql(column(), major, SqlType.REVOKE));
	}
	@Test
	void leaves2000Unchanged() {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server",8,0,0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(object(),SqlType.GRANT) instanceof SqlServer2005GrantObjectPrivilegeFactory);
		assertFalse(registry.getSqlFactory(column(),SqlType.GRANT) instanceof SqlServer2005GrantColumnPrivilegeFactory);
	}
	@Test
	void keepsStateGrantorAndGrantOptionThroughXml() throws Exception {
		final var p = object().setGrantorName("grantor]名").setGrantable(true).setState(PrivilegeState.Grant);
		p.getSpecifics().put("OBJECT_TYPE","U");
		final Catalog catalog = new Catalog("source"); catalog.getObjectPrivileges().add(p);
		catalog.getColumnPrivileges().add(column().setState(PrivilegeState.Revoke));
		final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertTrue(sql(restored.getObjectPrivileges().getFirst(),17,SqlType.GRANT).endsWith(" WITH GRANT OPTION AS [grantor]]名]"));
		assertTrue(sql(restored.getColumnPrivileges().getFirst(),17,SqlType.GRANT).startsWith("REVOKE UPDATE"));
		assertTrue(sql(object().setState(PrivilegeState.Deny),17,SqlType.GRANT).startsWith("DENY SELECT"));
	}
	@Test
	void cascadeIsExplicitAndInvalidRequestsFail() {
		final var p = object().setState(PrivilegeState.Deny); p.getSpecifics().put("CASCADE","true");
		assertTrue(sql(p,17,SqlType.GRANT).endsWith(" CASCADE"));
		p.setState(PrivilegeState.Grant); assertThrows(IllegalArgumentException.class,()->sql(p,17,SqlType.GRANT));
		p.getSpecifics().put("CASCADE","maybe"); assertThrows(IllegalArgumentException.class,()->sql(p,17,SqlType.REVOKE));
		for (var invalid : List.of(object().setHierarchy(false), object().setSpecificName("routine"), object().setSchemaName(null), object().setGranteeName(null), object().setPrivilege("ALL"), object().setPrivilege("SELECT; DROP TABLE t"), object().setState(PrivilegeState.Deny).setGrantable(true)))
			assertThrows(IllegalArgumentException.class,()->sql(invalid,17,SqlType.GRANT));
		final var missingGrantor = object(); missingGrantor.getSpecifics().put("OBJECT_TYPE","U");
		assertThrows(IllegalArgumentException.class,()->sql(missingGrantor,17,SqlType.GRANT));
		missingGrantor.setGrantorName("dbo"); missingGrantor.getSpecifics().put("OBJECT_TYPE","P");
		assertThrows(IllegalArgumentException.class,()->sql(missingGrantor,17,SqlType.GRANT));
		assertThrows(IllegalArgumentException.class,()->sql(column().setPrivilege("INSERT"),17,SqlType.GRANT));
		assertThrows(IllegalArgumentException.class,()->sql(column().setColumnName("x".repeat(129)),17,SqlType.GRANT));
	}
}
