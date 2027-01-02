/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import static org.junit.jupiter.api.Assertions.*;
import static dev.sqlapp.data.db.dialect.h2.metadata.H2DialectRoundTripTest.*;

import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.h2.H2_220;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.NullsDistinct;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

class H2UniqueNullTreatmentTest {
	private static NullsDistinct nulls(Table table) {
		return ((UniqueConstraint) table.getConstraints().get("U")).getNullsDistinct();
	}

	@ParameterizedTest
	@CsvSource({ "DISTINCT,Distinct,false,false", "NOT DISTINCT,NotDistinct,true,true", "ALL DISTINCT,AllDistinct,true,false" })
	void recreatesCompositeNullTreatment(String clause, NullsDistinct policy, boolean mixedRejected, boolean allRejected)
			throws Exception {
		try (var source = DriverManager.getConnection("jdbc:h2:mem:");
				var target = DriverManager.getConnection("jdbc:h2:mem:");
				var command = source.createStatement()) {
			command.execute("CREATE TABLE T(A INT,B INT,CONSTRAINT U UNIQUE NULLS " + clause + "(A,B))");
			var table = read(source, "PUBLIC").getTables().get("T");
			assertEquals(policy, nulls(table));
			String xml = table.asXml();
			create(target, table.clone());
			assertEquals(xml, table.asXml());
			assertEquals(policy, nulls(read(target, "PUBLIC").getTables().get("T")));
			for (var connection : new java.sql.Connection[] { source, target }) {
				try (var statement = connection.createStatement()) {
					statement.execute("INSERT INTO T VALUES(NULL,1),(NULL,NULL)");
					if (mixedRejected) {
						assertThrows(SQLException.class, () -> statement.execute("INSERT INTO T VALUES(NULL,1)"));
					} else {
						statement.execute("INSERT INTO T VALUES(NULL,1)");
					}
					if (allRejected) {
						assertThrows(SQLException.class, () -> statement.execute("INSERT INTO T VALUES(NULL,NULL)"));
					} else {
						statement.execute("INSERT INTO T VALUES(NULL,NULL)");
					}
				}
			}
		}
	}

	@Test
	void catalogColumnsAreIsolatedByVersion() throws Exception {
		var reader = new H2UniqueConstraintReader(DialectResolver.getInstance().getDialect("H2", 2, 3, 232));
		for (int minor : new int[] { 0, 1, 2, 3 }) {
			var version = new dev.sqlapp.data.schemas.ProductVersionInfo().setMajorVersion(2).setMinorVersion(minor);
			try (var sql = reader.getSqlSqlNode(version).eval(new dev.sqlapp.data.parameter.ParametersContext())) {
				assertEquals(minor >= 2, sql.getSql().contains("tc.NULLS_DISTINCT"));
			}
		}
	}

	@ParameterizedTest
	@CsvSource({ "REGULAR,Distinct", "Oracle,AllDistinct", "MSSQLServer,NotDistinct" })
	void recreatesImplicitCompatibilityModePolicyInRegularMode(String mode, NullsDistinct policy) throws Exception {
		try (var source = DriverManager.getConnection("jdbc:h2:mem:;MODE=" + mode);
				var target = DriverManager.getConnection("jdbc:h2:mem:");
				var statement = source.createStatement()) {
			statement.execute("CREATE TABLE T(A INT,B INT,CONSTRAINT U UNIQUE(A,B))");
			var table = read(source, "PUBLIC").getTables().get("T");
			assertEquals(policy, nulls(table));
			create(target, table);
			assertEquals(policy, nulls(read(target, "PUBLIC").getTables().get("T")));
		}
	}

	@Test
	void standaloneConstraintAndOldVersionValidation() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE T(A INT,CONSTRAINT U UNIQUE NULLS NOT DISTINCT(A))");
			var constraint = read(connection, "PUBLIC").getTables().get("T").getConstraints().get("U");
			var resolver = DialectResolver.getInstance();
			for (int minor : new int[] { 0, 1 }) {
				var dialect = resolver.getDialect("H2", 2, minor, 0);
				assertFalse(dialect instanceof H2_220);
				assertThrows(IllegalArgumentException.class,
						() -> dialect.createSqlFactoryRegistry().createSql(constraint, SqlType.CREATE));
			}
			assertInstanceOf(H2_220.class, resolver.getDialect("H2", 2, 2, 220));
			statement.execute("ALTER TABLE T DROP CONSTRAINT U");
			create(connection, constraint);
			statement.execute("INSERT INTO T VALUES(NULL)");
			assertThrows(SQLException.class, () -> statement.execute("INSERT INTO T VALUES(NULL)"));
		}
	}
}
