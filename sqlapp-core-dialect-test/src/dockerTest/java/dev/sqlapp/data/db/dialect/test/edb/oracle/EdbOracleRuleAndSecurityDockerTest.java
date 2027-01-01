/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.edb.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.sql.Connection;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle;
import dev.sqlapp.data.db.dialect.test.PostgresFamilySecurityAssertions;

/** The inherited PostgreSQL rules, roles, privileges and tablespaces on EPAS. */
class EdbOracleRuleAndSecurityDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { EpasContainer.EPAS14, EpasContainer.EPAS15, EpasContainer.EPAS16, EpasContainer.EPAS17 })
	void readsRecreatesAndAlters(String image) throws Exception {
		try (EpasContainer container = new EpasContainer(image)) {
			container.start();
			var directory = container.execInContainer("install", "-d", "/tmp/t space");
			assertEquals(0, directory.getExitCode(), directory.getStderr());
			try (Connection connection = container.admin().getConnection()) {
				assertInstanceOf(EdbOracle.class, DialectResolver.getInstance().getDialect(connection));
				PostgresFamilySecurityAssertions.verify(connection, "/tmp/t space");
			}
		}
	}
}
