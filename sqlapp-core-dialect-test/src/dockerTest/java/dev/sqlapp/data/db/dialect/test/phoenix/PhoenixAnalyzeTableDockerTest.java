/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.phoenix;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.phoenix.sql.PhoenixAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.phoenix.sql.PhoenixAnalyzeTableFactory.Scope;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Disposable containers only; no configured external database. The generated SQL
 * runs through sqlline in the container, which avoids a Phoenix client dependency.
 */
class PhoenixAnalyzeTableDockerTest {
	private static final Pattern PHYSICAL_NAME = Pattern.compile("MySchema:(\\w+)");

	@Test
	void gathersStatisticsOfEachScope() throws Exception {
		try (var container = new GenericContainer<>("boostport/hbase-phoenix-all-in-one:2.0-5.0")
				.waitingFor(Wait.forSuccessfulCommand("grep -q 'Master has completed initialization' /opt/hbase/logs/*.log")
						.withStartupTimeout(Duration.ofMinutes(3)))) {
			container.start();
			var factory = (PhoenixAnalyzeTableFactory) DialectResolver.getInstance().getDialect("Phoenix", 5, 0, 0)
					.createSqlFactoryRegistry().getSqlFactory(new Table("t"), SqlType.ANALYZE);
			var script = new StringBuilder("CREATE SCHEMA \"MySchema\";\n");
			for (var scope : Scope.values()) {
				String target = "\"MySchema\".\"T_" + scope + "\"";
				script.append("CREATE TABLE " + target + " (ID BIGINT PRIMARY KEY, KIND INTEGER);\n");
				script.append("CREATE INDEX I_" + scope + " ON " + target + " (KIND);\n");
				script.append("UPSERT INTO " + target + " VALUES (1, 1);\n");
			}
			script.append("USE \"MySchema\";\n");
			for (var scope : Scope.values()) {
				factory.setScope(scope);
				factory.getOptions().setDecorateSchemaName(scope != Scope.ALL);
				script.append(factory.createSql(new Table("T_" + scope).setSchemaName("MySchema")).getFirst().getSqlText())
						.append(";\n");
			}
			String output = run(container, script.toString());
			assertTrue(output.contains("Connected to: Phoenix (version 5.0)"), output);
			assertFalse(output.contains("Error:"), output);

			// The server writes the statistics after the statement returned
			var expected = Set.of("T_ALL", "I_ALL", "T_COLUMNS", "I_INDEX");
			Set<String> actual = Set.of();
			for (int attempt = 0; attempt < 5 && !expected.equals(actual); attempt++) {
				actual = new TreeSet<>();
				var matcher = PHYSICAL_NAME.matcher(run(container, "SELECT DISTINCT PHYSICAL_NAME FROM SYSTEM.STATS;\n"));
				while (matcher.find())
					actual.add(matcher.group(1));
			}
			assertEquals(expected, actual);

			factory.getOptions().setDecorateSchemaName(true);
			String missing = factory.createSql(new Table("MISSING").setSchemaName("MySchema")).getFirst().getSqlText();
			assertTrue(run(container, missing + ";\n").contains("ERROR 1012"));
		}
	}

	private static String run(GenericContainer<?> container, String script) throws Exception {
		container.copyFileToContainer(Transferable.of(script), "/tmp/statistics.sql");
		var result = container.execInContainer("sh", "-c", "HBASE_CONF_DIR=/opt/hbase/conf"
				+ " python /opt/phoenix-server/bin/sqlline.py localhost /tmp/statistics.sql 2>&1");
		return result.getStdout();
	}
}
