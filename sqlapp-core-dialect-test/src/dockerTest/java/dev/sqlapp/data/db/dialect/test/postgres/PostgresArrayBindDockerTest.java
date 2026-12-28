/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;

/** Binds Java arrays and collections as PostgreSQL arrays. */
class PostgresArrayBindDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void bindsArrays(final String image) throws Exception {
		final var container = ReusableTestcontainers
				.configure(new org.testcontainers.postgresql.PostgreSQLContainer(image));
		ReusableTestcontainers.start(container);
		try (var connection = container.createConnection("")) {
			PostgresArrayBindAssertions.verify(connection);
			final var dataSource = new org.postgresql.ds.PGSimpleDataSource();
			dataSource.setUrl(container.getJdbcUrl());
			dataSource.setUser(container.getUsername());
			dataSource.setPassword(container.getPassword());
			assertEquals(List.of(1, 3), SqlappJdbcClient.builder(dataSource).build().sql(PostgresArrayBindAssertions.ANY)
					.param("v", new LinkedHashSet<>(List.of("a", "c"))).query(Integer.class).list());
		} finally {
			ReusableTestcontainers.stop(container);
		}
	}
}
