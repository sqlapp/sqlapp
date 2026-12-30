/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.bulk;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_50;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_61;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;

class MariadbTablePublicationProviderTest {
	@Test void resolvesTheAtomicDdlBoundaryAndNumericVariantsOnlyForMariaDb() {
		for (final int[] v : new int[][] {{10,6,1},{10,7,0},{11,0,0},{11,4,0},{11,8,0},{12,1,0}}) {
			final var d=DialectResolver.getInstance().getDialect("MariaDB",v[0],v[1],v[2]);
			assertInstanceOf(Mariadb10_61.class,d);
			assertInstanceOf(MariadbTablePublicationProvider.class,TablePublicationProvider.resolve(d));
			assertInstanceOf(MariadbTablePublicationProvider.class,TablePublicationProvider.resolve(DialectHolder.getDialect(d,MySqlTinyInt1Mapping.NUMERIC)));
		}
		for (final int[] v : new int[][] {{10,5,0},{10,6,0}}) {
			final var d=DialectResolver.getInstance().getDialect("MariaDB",v[0],v[1],v[2]);
			assertEquals(Mariadb10_50.class,d.getClass());
			assertThrows(IllegalArgumentException.class,() -> TablePublicationProvider.resolve(d));
		}
		assertEquals(Mariadb10_50.class,DialectResolver.getInstance().getDialect("MariaDB",10,6,null).getClass());
		assertFalse(new MariadbTablePublicationProvider().supports(DialectResolver.getInstance().getDialect("MySQL",8,4,0)));
	}

	@Test void fingerprintsPreserveDefinitionTextWhileIgnoringOnlyNameAndCounter() {
		final String a="CREATE TABLE `a` (id int AUTO_INCREMENT, note varchar(50) DEFAULT ' AUTO_INCREMENT=55', ` AUTO_INCREMENT=77` int) ENGINE=InnoDB AUTO_INCREMENT=12 COMMENT=' AUTO_INCREMENT=99'";
		final String b=a.replace("CREATE TABLE `a`","CREATE TABLE `b`").replace("ENGINE=InnoDB AUTO_INCREMENT=12","ENGINE=InnoDB AUTO_INCREMENT=999");
		assertEquals(MariadbTablePublicationProvider.fingerprint(a,"a"),MariadbTablePublicationProvider.fingerprint(b,"b"));
		for (final String changed : List.of(a.replace("=55","=56"),a.replace("=77","=78"),a.replace("=99","=100"),a.replace("varchar(50)","varchar(51)")))
			assertNotEquals(MariadbTablePublicationProvider.fingerprint(a,"a"),MariadbTablePublicationProvider.fingerprint(changed,"a"));
		assertThrows(IllegalArgumentException.class,() -> MariadbTablePublicationProvider.fingerprint(a.replace("CREATE TABLE","CREATE TEMPORARY TABLE"),"a"));
	}

	@Test void refusesCallerTransactionsBeforeAnySql() {
		final var c=(Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},(p,m,a) -> {
			if (m.getName().equals("getAutoCommit")) return false;
			throw new AssertionError("No SQL may be used in a caller transaction");
		});
		assertThrows(IllegalArgumentException.class,() -> new MariadbTablePublicationProvider().inspect(c,List.of()));
	}
}
