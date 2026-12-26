package dev.sqlapp.data.db.command.datasource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.zaxxer.hikari.HikariConfig;

class JdbcApplicationNameTest {

	@Test
	void appliesDriverSpecificPropertyByJdbcUrl() {
		HikariConfig pg = config("jdbc:postgresql://localhost:5432/app");
		JdbcApplicationName.apply(pg, "sqlapp-applyMaintenance");
		assertEquals("sqlapp-applyMaintenance", pg.getDataSourceProperties().getProperty("ApplicationName"));
		assertEquals("sqlapp-applyMaintenance", pg.getPoolName());

		HikariConfig sqlserver = config("jdbc:sqlserver://localhost:1433;databaseName=app");
		JdbcApplicationName.apply(sqlserver, "sqlapp-applyMaintenance");
		assertEquals("sqlapp-applyMaintenance", sqlserver.getDataSourceProperties().getProperty("applicationName"));

		HikariConfig mysql = config("jdbc:mysql://localhost:3306/app");
		JdbcApplicationName.apply(mysql, "sqlapp-applyMaintenance");
		assertEquals("program_name:sqlapp-applyMaintenance",
				mysql.getDataSourceProperties().getProperty("connectionAttributes"));

		HikariConfig oracle = config("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
		JdbcApplicationName.apply(oracle, "sqlapp-applyMaintenance");
		assertEquals("sqlapp-applyMaintenance", oracle.getDataSourceProperties().getProperty("v$session.program"));

		HikariConfig db2 = config("jdbc:db2://localhost:50000/app");
		JdbcApplicationName.apply(db2, "sqlapp-applyMaintenance");
		assertEquals("sqlapp-applyMaintenance", db2.getDataSourceProperties().getProperty("clientProgramName"));
	}

	@Test
	void doesNotOverwriteUserConfiguredPropertyOrUrlParameter() {
		HikariConfig pgUrl = config("jdbc:postgresql://localhost:5432/app?ApplicationName=custom-app");
		JdbcApplicationName.apply(pgUrl, "sqlapp-applyMaintenance");
		assertNull(pgUrl.getDataSourceProperties().getProperty("ApplicationName"));

		HikariConfig pgProp = config("jdbc:postgresql://localhost:5432/app");
		pgProp.addDataSourceProperty("ApplicationName", "custom-prop");
		pgProp.setPoolName("custom-pool");
		JdbcApplicationName.apply(pgProp, "sqlapp-applyMaintenance");
		assertEquals("custom-prop", pgProp.getDataSourceProperties().getProperty("ApplicationName"));
		assertEquals("custom-pool", pgProp.getPoolName());

		HikariConfig mysqlExisting = config("jdbc:mysql://localhost:3306/app");
		mysqlExisting.addDataSourceProperty("connectionAttributes", "env:prod");
		JdbcApplicationName.apply(mysqlExisting, "sqlapp-applyMaintenance");
		assertEquals("env:prod,program_name:sqlapp-applyMaintenance",
				mysqlExisting.getDataSourceProperties().getProperty("connectionAttributes"));
	}

	@Test
	void leavesUnknownOrEmbeddedDriversWithoutDriverProperty() {
		HikariConfig h2 = config("jdbc:h2:mem:test");
		JdbcApplicationName.apply(h2, "sqlapp-applyMaintenance");
		assertEquals("sqlapp-applyMaintenance", h2.getPoolName());
		assertEquals(0, h2.getDataSourceProperties().size());
	}

	private static HikariConfig config(String url) {
		HikariConfig config = new HikariConfig();
		config.setJdbcUrl(url);
		return config;
	}
}
