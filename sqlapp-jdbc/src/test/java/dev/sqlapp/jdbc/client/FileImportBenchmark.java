/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

import org.h2.jdbcx.JdbcDataSource;

import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * Opt-in end-to-end measurement, not a timing assertion or an external DB test.
 */
public final class FileImportBenchmark {
	private FileImportBenchmark() {
	}

	public static void main(final String[] args) throws Exception {
		final int rows = Integer.parseInt(args[0]);
		if (rows < 1 || rows > 1_000_000) {
			throw new IllegalArgumentException("importRows must be between 1 and 1000000");
		}
		final var source = Files.createTempFile("sqlapp-import-benchmark-", ".csv");
		final var dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:import_benchmark;DB_CLOSE_DELAY=-1");
		try {
			try (var writer = Files.newBufferedWriter(source, StandardCharsets.UTF_8)) {
				writer.write("code,name\n");
				for (int i = 0; i < rows; i++) {
					writer.write("K" + i + ",employee " + i + "\n");
				}
			}
			final var catalog = WriteFixture.catalog();
			final var jdbc = SqlappJdbcClient.builder(dataSource).schema(catalog).register(Employee.class).build();
			try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
				for (var operation : jdbc.dialect().createSqlFactoryRegistry()
						.createSql(catalog.getSchemas().get(0).getTables().get("employee"), SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
				final var metadata = connection.getMetaData();
				System.out.println("database=" + metadata.getDatabaseProductVersion() + ", driver="
						+ metadata.getDriverVersion() + ", java=" + Runtime.version());
			}
			final var pools = ManagementFactory.getMemoryPoolMXBeans().stream()
					.filter(pool -> pool.getType() == MemoryType.HEAP).toList();
			pools.forEach(pool -> pool.resetPeakUsage());
			final long before = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
			final long started = System.nanoTime();
			final var result = jdbc.importFile(source).into(Employee.class).matchKey("code").merge();
			final long elapsed = System.nanoTime() - started;
			final long after = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
			final long peakSum = pools.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
			if (result.getReadRows() != rows || result.getRoute() != ImportRoute.JDBC_BATCH
					|| result.getTransactionOutcome() != TransactionOutcome.COMMITTED
					|| jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).count() != rows) {
				throw new AssertionError("Import count, route or commit outcome differs: " + result);
			}
			System.out.printf(Locale.ROOT,
					"rows=%d, distinctMatchKeys=%d, bytes=%d, seconds=%.3f, heapBefore=%d, heapAfter=%d, heapPoolPeakSum=%d%n",
					rows, rows, Files.size(source), elapsed / 1_000_000_000.0, before, after, peakSum);
			System.out.println("route=" + result.getRoute() + ", transaction=client-owned/"
					+ result.getTransactionOutcome() + ", indexes=identity PK + unique(code), target=initially empty");
		} finally {
			try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
				statement.execute("SHUTDOWN");
			} finally {
				Files.deleteIfExists(source);
			}
		}
	}
}
