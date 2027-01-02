/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AllowedHostsTest {

	@ParameterizedTest
	@ValueSource(strings = { "jdbc:h2:mem:test", "jdbc:h2:~/test", "jdbc:h2:file:/data/test", "jdbc:hsqldb:mem:x",
			"jdbc:hsqldb:file:x", "jdbc:sqlite:test.db", "jdbc:duckdb:", "jdbc:duckdb:/tmp/a.db",
			"jdbc:ucanaccess://C:/data/a.accdb", "jdbc:firebirdsql:embedded:/data/a.fdb" })
	void embeddedDatabasesNeedNoSetting(final String url) {
		assertTrue(AllowedHosts.isEmbedded(url));
		assertDoesNotThrow(() -> AllowedHosts.check(url));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "jdbc:postgresql://db.example.com:5432/app?user=a|db.example.com",
			"jdbc:postgresql://localhost:5432,prod:5433/app|localhost prod", "jdbc:postgresql:app|localhost",
			"jdbc:postgresql:///app|localhost", "jdbc:postgresql://[::1]:5432/app|::1",
			"jdbc:postgresql:///?service=prod|prod", "jdbc:mysql://user:p@ss@db:3306/app|db",
			"jdbc:mysql:replication://a:1,b:2/app|a b", "jdbc:mysql://address=(host=a)(port=1),b:2/app|a b",
			"jdbc:mysql://(host=a,port=1),(host=b,port=2)/app|a b", "jdbc:mysql://user@[a:1,b:2]/app|a b",
			"jdbc:mariadb://localhost/app|localhost", "jdbc:sqlserver://db\\inst:1433;databaseName=a|db",
			"jdbc:sqlserver://;serverName=db;databaseName=a|db",
			"jdbc:sqlserver://localhost:1433;failoverPartner=other;hostNameInCertificate=x|other localhost",
			"jdbc:oracle:thin:@//db:1521/XE|db", "jdbc:oracle:thin:@db:1521:XE|db", "jdbc:oracle:thin:@db:1521/XE|db",
			"jdbc:oracle:thin:scott/tiger@PROD_TNS|PROD_TNS", "jdbc:oracle:thin:@PROD_TNS?TNS_ADMIN=/x|PROD_TNS",
			"jdbc:oracle:thin:@tcps://a,b:1521/XE|a b",
			"jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=a)(PORT=1))(ADDRESS=(HOST = b)))|a b",
			"jdbc:h2:tcp://db:9092/test|db", "jdbc:hsqldb:hsql://db/x|db", "jdbc:db2://db:50000/a:user=x;|db",
			"jdbc:db2:ALIAS|ALIAS", "jdbc:sap://a:30015;b:30015/?x=y|a b", "jdbc:sybase:Tds:db:5000/a|db",
			"jdbc:jtds:sqlserver://db:1433/a|db",
			"jdbc:cloudspanner:/projects/p/instances/i/databases/d|/projects/p/instances/i/databases/d" })
	void findsEveryHost(final String url, final String hosts) {
		assertEquals(Set.of(hosts.split(" ")), AllowedHosts.hosts(url));
	}

	@Test
	void everyHostMustBeAllowed() {
		assertDoesNotThrow(() -> AllowedHosts.check(Set.of("localhost", "127.0.0.1", "::1"), List.of()));
		assertDoesNotThrow(() -> AllowedHosts.check(Set.of("localhost", "CI-DB"), List.of("ci-db")));
		final String message = assertThrows(DbTestException.class,
				() -> AllowedHosts.check(Set.of("ci-db", "prod"), List.of("ci-db"))).getMessage();
		assertTrue(message.contains("sqlapp.dbtest.allowedHosts=prod"), message);
		assertThrows(DbTestException.class, () -> AllowedHosts.check(Set.of(), List.of("ci-db")));
		assertThrows(DbTestException.class, () -> AllowedHosts.check("jdbc:oracle:thin:@ldap://x/y"));
		assertThrows(DbTestException.class, () -> AllowedHosts.check((String) null));
	}

	@Test
	void theFirstSettingWinsAndWildcardsAreRefused() {
		assertEquals(List.of("a", "b"), AllowedHosts.allowed("a, b", "c"));
		assertEquals(List.of("c"), AllowedHosts.allowed(null, "c"));
		assertEquals(List.of("from-file"), AllowedHosts.allowed(null, null));
		assertThrows(DbTestException.class, () -> AllowedHosts.allowed("*.example.com", null));
	}

	@Test
	void similarNamesAreNotLoopback() {
		assertFalse(AllowedHosts.isLoopback("localhost.example.com"));
		assertFalse(AllowedHosts.isLoopback("127.0.0.1.example.com"));
	}
}
