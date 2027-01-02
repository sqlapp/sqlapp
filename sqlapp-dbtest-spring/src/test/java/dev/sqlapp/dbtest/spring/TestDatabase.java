/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** H2 databases with one row that a rolled back test must leave as it is. */
final class TestDatabase {

	private TestDatabase() {
	}

	static DataSource create() {
		final var dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=FALSE", "SA", "");
		final var template = new JdbcTemplate(dataSource);
		template.execute("CREATE TABLE users (id INT PRIMARY KEY, name VARCHAR(20))");
		template.execute("INSERT INTO users VALUES (99, 'before')");
		return dataSource;
	}

	/** Reads outside every transaction, with the raw {@code DataSource}. */
	static String committed(final DataSource dataSource) {
		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT LISTAGG(name, ',') WITHIN GROUP (ORDER BY id) FROM users")) {
			rows.next();
			return rows.getString(1);
		} catch (final java.sql.SQLException e) {
			throw new IllegalStateException(e);
		}
	}
}
