package dev.sqlapp.data.db.dialect.mariadb.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_35;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.Schema;

class MariadbPackageReaderTest {
	@Test void gatesEveryVersionAndNumericVariant() {
		var resolver=DialectResolver.getInstance();
		for(var version:List.of(new int[]{10,2,7},new int[]{10,3,0},new int[]{10,3,4})) {
			var d=resolver.getDialect("MariaDB",version[0],version[1],version[2]);
			assertNull(d.getCatalogReader().getSchemaReader().getPackageReader());
			assertThrows(UnsupportedOperationException.class,()->d.createSqlFactoryRegistry().createSqlRequired(new Package("p"),SqlType.CREATE));
		}
		assertNull(resolver.getDialect("MariaDB",10,3,null).getCatalogReader().getSchemaReader().getPackageReader());
		for(var version:List.of(new int[]{10,3,5},new int[]{10,4,0},new int[]{10,5,0},new int[]{11,4,0},new int[]{12,1,0})) {
			var d=resolver.getDialect("MariaDB",version[0],version[1],version[2]);
			assertInstanceOf(MariadbPackageReader.class,d.getCatalogReader().getSchemaReader().getPackageReader());
			assertInstanceOf(MariadbPackageBodyReader.class,d.getCatalogReader().getSchemaReader().getPackageBodyReader());
			var numeric=dev.sqlapp.data.db.dialect.mariadb.DialectHolder.getDialect(d,MySqlTinyInt1Mapping.NUMERIC);
			assertNotNull(numeric.getCatalogReader().getSchemaReader().getPackageReader());
		}
		assertInstanceOf(Mariadb10_35.class,resolver.getDialect("MariaDB",10,3,5));
	}

	@Test void buildsCompleteDefinitionAndRetainsCreationContext() throws Exception {
		var values=new HashMap<String,String>();
		values.put("name","p`日本語");values.put("db","s`日本語");values.put("definer","O'Reilly`owner@localhost");
		values.put("security_type","INVOKER");values.put("comment","a'quote\\path");values.put("source","AS FUNCTION f RETURN INT; END");
		values.put("sql_mode","ORACLE,NO_BACKSLASH_ESCAPES");values.put("character_set_client","utf8mb4");values.put("collation_connection","utf8mb4_bin");values.put("db_collation","utf8mb4_general_ci");
		String[] columns={"sql_mode","character_set_client","collation_connection"};
		ResultSetMetaData metadata=(ResultSetMetaData)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(p,m,a)->switch(m.getName()) {
			case "getColumnCount"->columns.length;case "getColumnLabel","getColumnName"->columns[(int)a[0]-1];default->throw new UnsupportedOperationException(m.getName());
		});
		ResultSet row=(ResultSet)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(p,m,a)->switch(m.getName()) {
			case "getMetaData"->metadata;case "getString"->values.get(a[0] instanceof Integer i?columns[i-1]:a[0]);case "getTimestamp"->null;default->throw new UnsupportedOperationException(m.getName());
		});
		Package object=new Package(values.get("name"));MariadbPackageSources.read(row,object,"PACKAGE",true);
		String ddl=String.join("\n",object.getDefinition());assertTrue(ddl.startsWith("CREATE DEFINER = `O'Reilly``owner`@`localhost` PACKAGE `s``日本語`.`p``日本語` SQL SECURITY INVOKER"));
		assertTrue(ddl.contains("AS FUNCTION f RETURN INT; END"));assertEquals("ORACLE,NO_BACKSLASH_ESCAPES",object.getSpecifics().get("mysql_sql_mode"));
		assertEquals("'a''quote\\path'",MariadbPackageSources.literal(values.get("comment"),"NO_BACKSLASH_ESCAPES"));
		values.put("sql_mode","");values.put("source","FUNCTION f() RETURNS INT; END");
		Package emptyMode=new Package("p");MariadbPackageSources.read(row,emptyMode,"PACKAGE",true);
		Package xml=dev.sqlapp.data.schemas.SchemaUtils.readXml(new java.io.StringReader(emptyMode.asXml()));
		assertEquals("true",xml.getSpecifics().get("mariadb_sql_mode_empty"));
		assertThrows(IllegalArgumentException.class,()->DialectResolver.getInstance().getDialect("MariaDB",10,3,5).createSqlFactoryRegistry().createSqlRequired(xml,SqlType.CREATE));
		values.put("source","");assertThrows(SQLException.class,()->MariadbPackageSources.read(row,new Package("p"),"PACKAGE",true));
	}

	@Test void keepsUtf8AliasesWhenServerInventoryUsesTheCanonicalName() {
		int[] next={0},queries={0};var loader=Connection.class.getClassLoader();
		ResultSet rows=(ResultSet)Proxy.newProxyInstance(loader,new Class<?>[]{ResultSet.class},(p,m,a)->switch(m.getName()) {
			case "next"->next[0]++==0;case "getString"->"utf8mb3";case "close"->null;default->throw new UnsupportedOperationException(m.getName());
		});
		Statement statement=(Statement)Proxy.newProxyInstance(loader,new Class<?>[]{Statement.class},(p,m,a)->switch(m.getName()) {
			case "executeQuery"->rows;case "close"->null;default->throw new UnsupportedOperationException(m.getName());
		});
		Connection connection=(Connection)Proxy.newProxyInstance(loader,new Class<?>[]{Connection.class},(p,m,a)->{
			if(m.getName().equals("createStatement")){queries[0]++;return statement;}throw new UnsupportedOperationException(m.getName());
		});
		String sql=MariadbPackageSources.query(connection,"PACKAGE",true);
		assertTrue(sql.contains("WHEN 'utf8' THEN CONVERT(p.body USING utf8mb4)"));assertTrue(sql.contains("WHEN 'utf8mb3'"));assertTrue(sql.contains("WHEN 'utf8mb4'"));
		assertTrue(MariadbPackageSources.query(connection,"PACKAGE",false).contains("NULL AS source"));assertEquals(1,queries[0]);
	}

	@Test void createsDropsAndChangesWithoutLosingAttachedBody() {
		var d=DialectResolver.getInstance().getDialect("MariaDB",11,4,0);var registry=d.createSqlFactoryRegistry();
		Schema before=new Schema("s");Package old=new Package("p").setDefinition("CREATE PACKAGE s.p FUNCTION f() RETURNS INT; END");
		PackageBody oldBody=new PackageBody("p").setDefinition("CREATE PACKAGE BODY s.p FUNCTION f() RETURNS INT RETURN 1; END");
		before.getPackages().add(old);before.getPackageBodies().add(oldBody);Schema after=before.clone();
		after.getPackages().get("p").setDefinition("CREATE PACKAGE s.p COMMENT 'changed' FUNCTION f() RETURNS INT; END");
		var changes=registry.createSql(old.diff(after.getPackages().get("p")),SqlType.ALTER);
		assertEquals(2,changes.size());assertTrue(changes.get(0).getSqlText().startsWith("CREATE OR REPLACE PACKAGE "));assertTrue(changes.get(1).getSqlText().startsWith("CREATE OR REPLACE PACKAGE BODY "));
		assertTrue(registry.createSqlRequired(old,SqlType.DROP).getFirst().getSqlText().contains("PACKAGE"));
		assertTrue(registry.createSqlRequired(oldBody,SqlType.DROP).getFirst().getSqlText().contains("PACKAGE BODY"));
		after.getPackageBodies().clear();assertThrows(IllegalArgumentException.class,()->registry.createSql(old.diff(after.getPackages().get("p")),SqlType.ALTER));
		assertThrows(IllegalArgumentException.class,()->registry.createSqlRequired(new Package("p"),SqlType.CREATE));
		assertThrows(IllegalArgumentException.class,()->registry.createSqlRequired(new Package("p").setDefinition("CREATE PACKAGE BODY p AS END"),SqlType.CREATE));
	}
}
