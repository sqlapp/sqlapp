/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.maven;

import java.io.File;
import java.util.List;
import java.util.Map;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.db.command.ExportSchemaXmlCommand;
import dev.sqlapp.data.db.command.datasource.DataSourceConfigFiles;
import dev.sqlapp.jdbc.SqlappDataSource;

/** Goal {@code exportSchemaXml}: reads a database and writes Schema XML. */
public class ExportSchemaXmlMojo extends AbstractSqlappMojo {

	@GoalParameter
	List<File> dataSourceFiles;
	@GoalParameter
	String jdbcUrl;
	@GoalParameter
	String username;
	@GoalParameter
	String password;
	@GoalParameter
	String passwordEnv;
	@GoalParameter
	String driverClassName;
	@GoalParameter
	String target;
	@GoalParameter
	File outputDirectory;
	@GoalParameter
	String outputFileName;
	@GoalParameter
	List<String> includeSchemas;
	@GoalParameter
	List<String> excludeSchemas;
	@GoalParameter
	List<String> includeTables;
	@GoalParameter
	List<String> excludeTables;
	@GoalParameter
	boolean onlyCurrentSchema;
	@GoalParameter
	boolean dumpRows;
	@GoalParameter
	List<String> includeRowDumpTables;
	@GoalParameter
	List<String> excludeRowDumpTables;

	@Override
	void executeGoal() {
		final var command = new ExportSchemaXmlCommand();
		command.setTarget(target);
		command.setOutputDirectory(outputDirectory);
		if (outputFileName != null) {
			command.setOutputFileName(outputFileName);
		}
		command.setIncludeSchemas(toArray(includeSchemas));
		command.setExcludeSchemas(toArray(excludeSchemas));
		command.setIncludeTables(toArray(includeTables));
		command.setExcludeTables(toArray(excludeTables));
		command.setOnlyCurrentSchema(onlyCurrentSchema);
		command.setDumpRows(dumpRows);
		command.setIncludeRowDumpTables(toArray(includeRowDumpTables));
		command.setExcludeRowDumpTables(toArray(excludeRowDumpTables));
		final List<File> files = dataSourceFiles == null ? List.of() : dataSourceFiles;
		final Map<String, Object> settings = DataSourceConfigFiles.read(files.stream().map(File::toPath).toList());
		final HikariConfig config = toConfig(settings);
		final Map<String, String> dialectOptions = DataSourceConfigFiles.dialectOptions(settings,
				DataSourceConfigFiles.systemLookup());
		try (var pool = new HikariDataSource(config)) {
			// The wrapper logs every catalog query, so use it only when it is needed.
			command.setDataSource(dialectOptions.isEmpty() && !getLog().isDebugEnabled() ? pool
					: new SqlappDataSource(pool).setDialectOptions(dialectOptions));
			run(command);
			getLog().info("Schema XML: " + command.getOutputFileFullPath());
		}
	}

	/** Settings files first; the parameters of the goal override them. */
	private HikariConfig toConfig(final Map<String, Object> settings) {
		final var config = new HikariConfig();
		final var unknown = DataSourceConfigFiles.applyTo(config, settings, DataSourceConfigFiles.systemLookup());
		if (!unknown.isEmpty()) {
			getLog().warn("Ignored unknown data source setting(s): " + String.join(", ", unknown)
					+ ". Use HikariCP names such as jdbcUrl, username or passwordEnv.");
		}
		if (jdbcUrl != null) {
			config.setJdbcUrl(jdbcUrl);
		}
		if (username != null) {
			config.setUsername(username);
		}
		if (password != null) {
			config.setPassword(password);
		} else if (passwordEnv != null) {
			config.setPassword(DataSourceConfigFiles.password(Map.of(DataSourceConfigFiles.PASSWORD_ENV, passwordEnv),
					DataSourceConfigFiles.systemLookup()));
		}
		if (config.getJdbcUrl() == null && config.getDataSourceClassName() == null) {
			throw new IllegalArgumentException("No database is configured. Set jdbcUrl (-Dsqlapp.jdbcUrl=...)"
					+ " or dataSourceFiles (-Dsqlapp.dataSourceFiles=datasource.yaml).");
		}
		if (driverClassName != null) {
			config.setDriverClassName(driverClassName);
		}
		if (config.getMaximumPoolSize() < 1) {
			config.setMaximumPoolSize(5);
		}
		if (config.getMinimumIdle() < 0) {
			config.setMinimumIdle(0);
		}
		return config;
	}
}
