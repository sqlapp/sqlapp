/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.bulk;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.DialectHolder;
import dev.sqlapp.data.db.dialect.mysql.MySql801;
import dev.sqlapp.data.db.dialect.mysql.MySql803;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;

class MySqlTablePublicationProviderTest {
	@Test void resolvesTheAtomicDdlBoundaryAndNumericVariantsOnlyForMySql() {
		for (final int[] v : new int[][] {{8,0,3},{8,0,11},{8,0,16},{8,0,19},{8,4,0},{9,0,0}}) {
			final var d=DialectResolver.getInstance().getDialect("MySQL",v[0],v[1],v[2]);
			assertInstanceOf(MySql803.class,d);
			assertInstanceOf(MySqlTablePublicationProvider.class,TablePublicationProvider.resolve(d));
			assertInstanceOf(MySqlTablePublicationProvider.class,TablePublicationProvider.resolve(DialectHolder.getDialect(d,MySqlTinyInt1Mapping.NUMERIC)));
		}
		for (final int[] v : new int[][] {{5,7,0},{8,0,0},{8,0,1},{8,0,2}}) {
			final var d=DialectResolver.getInstance().getDialect("MySQL",v[0],v[1],v[2]);
			assertThrows(IllegalArgumentException.class,() -> TablePublicationProvider.resolve(d));
		}
		assertEquals(MySql801.class,DialectResolver.getInstance().getDialect("MySQL",8,0,2).getClass());
		assertEquals(dev.sqlapp.data.db.dialect.mysql.MySql800.class,DialectResolver.getInstance().getDialect("MySQL",8,0,null).getClass());
		assertEquals(MySql803.class,DialectHolder.mysql801Dialect.getNextVersionDialect().getClass());
		assertFalse(new MySqlTablePublicationProvider().supports(DialectResolver.getInstance().getDialect("MariaDB",11,4,0)));
	}

	@Test void fingerprintsPreserveDefinitionTextWhileIgnoringOnlyNameAndCounter() {
		final String a="CREATE TABLE `a` (id int AUTO_INCREMENT, note varchar(50) DEFAULT ' AUTO_INCREMENT=55', ` AUTO_INCREMENT=77` int) ENGINE=InnoDB AUTO_INCREMENT=12 COMMENT=' AUTO_INCREMENT=99'";
		final String b=a.replace("CREATE TABLE `a`","CREATE TABLE `b`").replace("ENGINE=InnoDB AUTO_INCREMENT=12","ENGINE=InnoDB AUTO_INCREMENT=999");
		assertEquals(MySqlTablePublicationProvider.fingerprint(a,"a"),MySqlTablePublicationProvider.fingerprint(b,"b"));
		for (final String changed : List.of(a.replace("=55","=56"),a.replace("=77","=78"),a.replace("=99","=100"),a.replace("varchar(50)","varchar(51)")))
			assertNotEquals(MySqlTablePublicationProvider.fingerprint(a,"a"),MySqlTablePublicationProvider.fingerprint(changed,"a"));
		assertThrows(IllegalArgumentException.class,() -> MySqlTablePublicationProvider.fingerprint(a.replace("CREATE TABLE","CREATE TEMPORARY TABLE"),"a"));
	}

	@Test void retainsFilenameSuffixesAndRejectsUnverifiedDriverStateBeforeSql() {
		assertEquals("aux@@@",MySqlTablePublicationProvider.dictionaryName("aux"));
		assertEquals("a@0060@65e5@672c@8a9e",MySqlTablePublicationProvider.dictionaryName("a`日本語"));
		final var c=(Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},(p,m,a) -> {
			if (m.getName().equals("getAutoCommit")) return true;
			if (m.getName().equals("isWrapperFor")) return false;
			throw new AssertionError("No SQL may precede native transaction-state validation");
		});
		assertThrows(IllegalArgumentException.class,() -> new MySqlTablePublicationProvider().inspect(c,List.of()));
	}

	@Test void refusesCallerTransactionsBeforeAnySql() {
		final var c=(Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},(p,m,a) -> {
			if (m.getName().equals("getAutoCommit")) return false;
			throw new AssertionError("No SQL may be used in a caller transaction");
		});
		assertThrows(IllegalArgumentException.class,() -> new MySqlTablePublicationProvider().inspect(c,List.of()));
	}

	@Test void rejectsSystemSchemaMutationBeforeBorrowingTheConnection() {
		final var c=(Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},
				(p,m,a) -> { throw new AssertionError("System schemas must fail before connection access"); });
		for (final String schema : List.of("mysql","MYSQL","information_schema","performance_schema","sys")) {
			final var target=new dev.sqlapp.data.schemas.Table("user").setSchemaName(schema);
			final var stage=new dev.sqlapp.data.schemas.Table("stage").setSchemaName(schema);
			assertThrows(IllegalArgumentException.class,() -> new MySqlTablePublicationProvider().createStage(c,target,stage));
			assertThrows(IllegalArgumentException.class,() -> new MySqlTablePublicationProvider().dropStage(c,stage,"1"));
		}
	}
}
