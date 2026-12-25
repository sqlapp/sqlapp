package dev.sqlapp.data.db.command.datasource;

import java.util.Locale;
import java.util.Properties;

import com.zaxxer.hikari.HikariConfig;

/**
 * Applies a database session application name to a {@link HikariConfig}
 * according to the JDBC URL product, without overwriting a value the user
 * already configured in the URL or {@code dataSourceProperties}.
 */
public final class JdbcApplicationName {

	private JdbcApplicationName() {
	}

	/**
	 * Applies {@code applicationName} to {@code config} when it is non-blank.
	 * Unknown JDBC URLs are left untouched so drivers that reject unrecognized
	 * properties (such as H2 or HSQLDB) never fail.
	 */
	public static void apply(final HikariConfig config, final String applicationName) {
		if (config == null || applicationName == null) {
			return;
		}
		final String trimmed = applicationName.trim();
		if (trimmed.isEmpty()) {
			return;
		}
		if (config.getPoolName() == null || config.getPoolName().isBlank()) {
			config.setPoolName(trimmed);
		}
		final String url = config.getJdbcUrl();
		if (url == null || url.isBlank()) {
			return;
		}
		final String lowerUrl = url.toLowerCase(Locale.ROOT);
		if (lowerUrl.startsWith("jdbc:postgresql:") || lowerUrl.startsWith("jdbc:yugabytedb:")
				|| lowerUrl.startsWith("jdbc:aws-wrapper:postgresql:")) {
			addIfAbsent(config, lowerUrl, "ApplicationName", trimmed);
		} else if (lowerUrl.startsWith("jdbc:sqlserver:")) {
			addIfAbsent(config, lowerUrl, "applicationName", trimmed);
		} else if (lowerUrl.startsWith("jdbc:mysql:") || lowerUrl.startsWith("jdbc:mariadb:")
				|| lowerUrl.startsWith("jdbc:aws-wrapper:mysql:")) {
			applyMySqlConnectionAttribute(config, lowerUrl, trimmed);
		} else if (lowerUrl.startsWith("jdbc:oracle:")) {
			addIfAbsent(config, lowerUrl, "v$session.program", trimmed);
		} else if (lowerUrl.startsWith("jdbc:db2:")) {
			addIfAbsent(config, lowerUrl, "clientProgramName", trimmed);
		} else if (lowerUrl.startsWith("jdbc:sap:")) {
			addIfAbsent(config, lowerUrl, "SESSIONVARIABLE:APPLICATION", trimmed);
		} else if (lowerUrl.startsWith("jdbc:clickhouse:") || lowerUrl.startsWith("jdbc:ch:")) {
			addIfAbsent(config, lowerUrl, "client_name", trimmed);
		} else if (lowerUrl.startsWith("jdbc:vertica:")) {
			addIfAbsent(config, lowerUrl, "SessionLabel", trimmed);
		} else if (lowerUrl.startsWith("jdbc:firebirdsql:")) {
			addIfAbsent(config, lowerUrl, "processName", trimmed);
		} else if (lowerUrl.startsWith("jdbc:informix-sqli:")) {
			addIfAbsent(config, lowerUrl, "CLIENT_LABEL", trimmed);
		}
	}

	private static void addIfAbsent(final HikariConfig config, final String lowerUrl, final String propertyName,
			final String value) {
		if (hasProperty(config.getDataSourceProperties(), propertyName)
				|| urlContainsParam(lowerUrl, propertyName)) {
			return;
		}
		config.addDataSourceProperty(propertyName, value);
	}

	private static void applyMySqlConnectionAttribute(final HikariConfig config, final String lowerUrl,
			final String value) {
		if (lowerUrl.contains("program_name:")) {
			return;
		}
		final Properties props = config.getDataSourceProperties();
		final String existingKey = findKeyIgnoreCase(props, "connectionAttributes");
		if (existingKey != null) {
			final String existing = props.getProperty(existingKey, "");
			if (existing.toLowerCase(Locale.ROOT).contains("program_name:")) {
				return;
			}
			final String updated = existing.isBlank() ? "program_name:" + value : existing + ",program_name:" + value;
			config.addDataSourceProperty(existingKey, updated);
			return;
		}
		if (urlContainsParam(lowerUrl, "connectionAttributes")) {
			return;
		}
		config.addDataSourceProperty("connectionAttributes", "program_name:" + value);
	}

	private static boolean hasProperty(final Properties props, final String propertyName) {
		return findKeyIgnoreCase(props, propertyName) != null;
	}

	private static String findKeyIgnoreCase(final Properties props, final String propertyName) {
		if (props == null) {
			return null;
		}
		for (final String name : props.stringPropertyNames()) {
			if (name.equalsIgnoreCase(propertyName)) {
				return name;
			}
		}
		return null;
	}

	private static boolean urlContainsParam(final String lowerUrl, final String propertyName) {
		final String target = propertyName.toLowerCase(Locale.ROOT) + "=";
		return lowerUrl.contains("?" + target) || lowerUrl.contains("&" + target) || lowerUrl.contains(";" + target)
				|| lowerUrl.contains(":" + target);
	}
}
