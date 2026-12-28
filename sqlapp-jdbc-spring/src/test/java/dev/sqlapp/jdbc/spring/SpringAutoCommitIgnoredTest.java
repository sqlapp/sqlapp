/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.WriteException;

/** A driver that ignores setAutoCommit(false), as the Databricks driver does. */
class SpringAutoCommitIgnoredTest {

	public record Item(Integer id, String name) {
	}

	private static DataSource ignoringAutoCommitOff(final DataSource target) {
		return new DelegatingDataSource(target) {
			@Override
			public Connection getConnection() throws java.sql.SQLException {
				final Connection connection = super.getConnection();
				return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							if ("setAutoCommit".equals(method.getName())) {
								return null;
							}
							try {
								return method.invoke(connection, args);
							} catch (final InvocationTargetException e) {
								throw e.getCause();
							}
						});
			}
		};
	}

	@Test
	void springWritesFailAndNothingIsWritten() {
		final DriverManagerDataSource raw = new DriverManagerDataSource(
				"jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		final JdbcTemplate template = new JdbcTemplate(raw);
		template.execute("CREATE TABLE \"item\" (\"id\" INT PRIMARY KEY, \"name\" VARCHAR(20))");
		final DataSource dataSource = ignoringAutoCommitOff(raw);
		final Table table = new Table("item");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("pk_item", table.getColumns().get("id"));
		final SqlappJdbcClient jdbc = SqlappJdbcSpring.builder(dataSource).schema(table).register(Item.class).build();
		final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		final WriteException e = assertThrows(WriteException.class,
				() -> transaction.executeWithoutResult(status -> jdbc.insert(new Item(1, "a"))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason(), e.getMessage());
		assertEquals(List.of(), template.queryForList("SELECT \"name\" FROM \"item\"", String.class));
	}
}
