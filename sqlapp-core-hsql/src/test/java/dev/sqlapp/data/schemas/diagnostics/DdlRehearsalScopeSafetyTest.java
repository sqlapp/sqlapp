/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.hsql.Hsql;
import dev.sqlapp.data.db.dialect.hsql.metadata.HsqlCatalogReader;
import dev.sqlapp.data.db.dialect.hsql.metadata.HsqlSchemaReader;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class DdlRehearsalScopeSafetyTest {
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void caseVariantReturnedByReaderRefusesBeforeAnyCreateOrDrop(boolean populated) throws Exception {
		final AtomicInteger statements = new AtomicInteger();
		final JDBCDataSource dataSource = new JDBCDataSource() {
			@Override public Connection getConnection() throws java.sql.SQLException {
				final Connection delegate = super.getConnection();
				return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
						(proxy, method, args) -> {
							if (method.getName().equals("createStatement")) statements.incrementAndGet();
							try { return method.invoke(delegate, args); }
							catch (InvocationTargetException e) { throw e.getCause(); }
						});
			}
		};
		dataSource.setUrl("jdbc:hsqldb:mem:scope" + UUID.randomUUID().toString().replace("-", ""));
		dataSource.setUser("SA");
		dataSource.setPassword("");
		final Hsql dialect = new Hsql(null) {
			@Override public CatalogReader getCatalogReader() {
				return new HsqlCatalogReader(this) {
					@Override protected SchemaReader newSchemaReader() {
						return new HsqlSchemaReader(getDialect()) {
							@Override public List<Schema> getAllFull(Connection connection) {
								Schema schema = new Schema("mydb");
								if (populated) schema.getTables().add(new Table("EXISTING"));
								return List.of(schema);
							}
						};
					}
				};
			}
		};
		try {
			Schema before = new Schema("MyDb");
			Schema after = before.clone();
			after.getTables().add(new Table("NEW_TABLE"));
			var failure = assertThrows(DiagnosticConfigurationException.class,
					() -> DdlRehearsal.run(before, after, DdlRehearsalOptions.of(dataSource), c -> dialect));
			assertTrue(failure.getMessage().contains("case mismatch"), failure.getMessage());
			assertEquals(0, statements.get(), "No CREATE, migration or DROP may execute after an ambiguous lookup");
		} finally {
			try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) { statement.execute("SHUTDOWN"); }
		}
	}
}
