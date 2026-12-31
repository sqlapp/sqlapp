package dev.sqlapp.data.db.dialect.mysql.util;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySql576;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.TableSpaceFile;

/** Creates/drops general InnoDB tablespaces on an idle, UTF-8 MySQL connection. */
public final class MySqlTableSpaces {
	private MySqlTableSpaces() { }

	/** Uses the server defaults and one explicitly supplied datafile path. */
	public static List<SqlOperation> create(Connection connection, String name, String datafile) throws SQLException {
		final TableSpace space = new TableSpace(name);
		space.getTableSpaceFiles().add(new TableSpaceFile(datafile, datafile));
		return create(connection, space);
	}

	/** Executes DDL (implicit commit); preserves the supplied model and returns executed SQL. */
	public static List<SqlOperation> create(Connection connection, TableSpace space) throws SQLException {
		return execute(connection, space, SqlType.CREATE);
	}

	/** Missing and nonempty tablespaces fail; member tables are never moved or dropped. */
	public static List<SqlOperation> drop(Connection connection, String name) throws SQLException {
		return drop(connection, new TableSpace(name));
	}

	public static List<SqlOperation> drop(Connection connection, TableSpace space) throws SQLException {
		return execute(connection, space, SqlType.DROP);
	}

	private static List<SqlOperation> execute(Connection connection, TableSpace space, SqlType type) throws SQLException {
		if (!connection.getAutoCommit()) throw new IllegalArgumentException("MySqlTableSpaces requires autocommit and no active transaction: DDL implicitly commits");
		if (!connection.isWrapperFor(com.mysql.cj.jdbc.JdbcConnection.class)) {
			throw new IllegalArgumentException("MySqlTableSpaces requires Connector/J to verify that no transaction is active");
		}
		if (connection.unwrap(com.mysql.cj.jdbc.JdbcConnection.class).getSession().getServerSession().inTransactionOnServer()) {
			throw new IllegalArgumentException("MySqlTableSpaces cannot run inside an active transaction");
		}
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (!"MySQL".equalsIgnoreCase(dialect.getProductName()) || !(dialect instanceof MySql576)) {
			throw new IllegalArgumentException("MySqlTableSpaces requires MySQL 5.7.6+");
		}
		final var operations = dialect.createSqlFactoryRegistry().createSqlRequired(space, type);
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT @@innodb_page_size, @@SESSION.character_set_client, @@SESSION.character_set_connection")) {
			if (!rows.next()) throw new SQLException("MySQL tablespace session context is unavailable");
			if (!"utf8mb4".equalsIgnoreCase(rows.getString(2)) || !"utf8mb4".equalsIgnoreCase(rows.getString(3))) {
				throw new IllegalArgumentException("MySqlTableSpaces requires character_set_client and character_set_connection=utf8mb4");
			}
			final String page = space.getSpecifics().get("PAGE_SIZE");
			if (type == SqlType.CREATE && page != null && Long.parseLong(page) != rows.getLong(1)) {
				throw new IllegalArgumentException("Source PAGE_SIZE differs from target innodb_page_size; recreate the model for the target explicitly");
			}
		}
		try (var statement = connection.createStatement()) {
			for (var operation : operations) statement.execute(operation.getSqlText());
		}
		return operations;
	}
}
