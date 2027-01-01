package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;

class SqlServerRoutinePrivilegeSqlTest {
	private static RoutinePrivilege permission() {
		return new RoutinePrivilege().setSchemaName("schema].名").setObjectName("routine].名")
				.setPrivilege("EXECUTE").setGranteeName("role]name");
	}
	private static String sql(RoutinePrivilege p,int major,SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server",major,0,0).createSqlFactoryRegistry()
				.createSqlRequired(p,type).getFirst().getSqlText();
	}
	@ParameterizedTest
	@ValueSource(ints={9,10,11,12,13,14,15,16,17})
	void versionBoundaryAndState(int major) {
		final var dialect=DialectResolver.getInstance().getDialect("Microsoft SQL Server",major,0,0);
		assertNotNull(dialect.getCatalogReader().getRoutinePrivilegeReader());
		assertEquals("GRANT EXECUTE ON OBJECT::[schema]].名].[routine]].名] TO [role]]name]",sql(permission(),major,SqlType.GRANT));
		assertTrue(sql(permission().setState(PrivilegeState.Deny),major,SqlType.GRANT).startsWith("DENY EXECUTE"));
		assertTrue(sql(permission(),major,SqlType.REVOKE).startsWith("REVOKE EXECUTE"));
	}
	@Test
	void leaves2000Unchanged() {
		final var dialect=DialectResolver.getInstance().getDialect("Microsoft SQL Server",8,0,0);
		assertNull(dialect.getCatalogReader().getRoutinePrivilegeReader());
		assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(permission(),SqlType.GRANT) instanceof SqlServer2005GrantRoutinePrivilegeFactory);
	}
	@Test
	void keepsGrantorOptionsAndRoutineIdentityThroughXml() throws Exception {
		final var p=permission().setGrantorName("grantor]名").setGrantable(true).setSpecificName("routine].名");
		p.getSpecifics().put("OBJECT_TYPE","P");
		final Catalog catalog=new Catalog("source"); catalog.getRoutinePrivileges().add(p);
		final Catalog restored=SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertEquals(p.getSpecificName(),restored.getRoutinePrivileges().getFirst().getSpecificName());
		assertTrue(sql(restored.getRoutinePrivileges().getFirst(),17,SqlType.GRANT).endsWith("WITH GRANT OPTION AS [grantor]]名]"));
	}
	@Test
	void checksRoutineKindsAndPermissionNames() {
		for(String kind:List.of("P","FN","IF","TF")) {
			final var p=permission().setGrantorName("dbo"); p.getSpecifics().put("OBJECT_TYPE",kind);
			if(kind.equals("P")||kind.equals("FN")) assertTrue(sql(p,17,SqlType.GRANT).startsWith("GRANT EXECUTE"));
			else assertThrows(IllegalArgumentException.class,()->sql(p,17,SqlType.GRANT));
			p.setPrivilege("SELECT");
			if(kind.equals("IF")||kind.equals("TF")) assertTrue(sql(p,17,SqlType.GRANT).startsWith("GRANT SELECT"));
			else assertThrows(IllegalArgumentException.class,()->sql(p,17,SqlType.GRANT));
		}
		for(String kind:List.of("U","V","PC","FS","FT","AF","X")) {
			final var p=permission().setGrantorName("dbo"); p.getSpecifics().put("OBJECT_TYPE",kind);
			assertThrows(IllegalArgumentException.class,()->sql(p,17,SqlType.GRANT));
		}
		assertThrows(IllegalArgumentException.class,()->sql(permission().setSpecificName("other;1"),17,SqlType.GRANT));
		assertThrows(IllegalArgumentException.class,()->sql(permission().setPrivilege("ALL"),17,SqlType.GRANT));
		assertThrows(IllegalArgumentException.class,()->sql(permission().setState(PrivilegeState.Deny).setGrantable(true),17,SqlType.GRANT));
	}
}
