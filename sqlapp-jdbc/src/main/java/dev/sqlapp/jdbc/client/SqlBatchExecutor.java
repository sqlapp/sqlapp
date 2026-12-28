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

import java.io.IOException;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.SqlRegistry;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Executes bounded groups while keeping supplied bind resources alive until
 * execution.
 */
final class SqlBatchExecutor {
	private SqlBatchExecutor() {
	}

	static long[] execute(final Connection connection, final Dialect dialect, final SqlNode node, final String identity,
			final List<Map<String, Object>> rows, final Integer timeout, final int batchSize, final SqlLog log,
			final SqlRegistry includeRegistry) {
		final List<Long> counts = new ArrayList<>();
		String sql = null;
		try {
			final boolean batching = connection.getMetaData().supportsBatchUpdates();
			for (int start = 0; start < rows.size();) {
				try (Chunk chunk = new Chunk()) {
					final int end = start + Math.min(batchSize, rows.size() - start);
					for (int i = start; i < end; i++) {
						chunk.inputs.add(EvaluatedSql.evaluate(node, rows.get(i), identity, dialect, includeRegistry));
					}
					for (int i = 0; i < chunk.inputs.size();) {
						final EvaluatedSql first = chunk.inputs.get(i);
						sql = first.sql();
						int endGroup = i + 1;
						if (batching) {
							while (endGroup < chunk.inputs.size() && sql.equals(chunk.inputs.get(endGroup).sql())) {
								endGroup++;
							}
						}
						first.log(log);
						try (PreparedStatement statement = first.prepareUpdate(connection, timeout)) {
							if (batching) {
								for (int row = i; row < endGroup; row++) {
									if (row != i && log.values()) {
										chunk.inputs.get(row).log(log);
									}
									if (row != i) {
										chunk.inputs.get(row).bindUpdate(statement);
									}
									statement.addBatch();
								}
								final int[] reported;
								try {
									reported = statement.executeBatch();
								} catch (final BatchUpdateException e) {
									final long[] partial = e.getLargeUpdateCounts();
									if (partial != null) {
										for (final long count : partial) {
											counts.add(count);
										}
									}
									throw e;
								}
								boolean failed = reported.length != endGroup - i;
								for (final int count : reported) {
									counts.add((long) count);
									failed |= count < 0 && count != Statement.SUCCESS_NO_INFO;
								}
								if (failed) {
									throw new SQLException("The driver returned failed or incomplete batch counts");
								}
							} else {
								counts.add((long) statement.executeUpdate());
							}
						}
						i = endGroup;
					}
					start = end;
				}
			}
			return counts.stream().mapToLong(Long::longValue).toArray();
		} catch (final SQLException e) {
			throw SqlappJdbcException.withSql(new SqlBatchException(identity, counts, e), sql);
		} catch (final IOException e) {
			throw new SqlappJdbcException("Cannot release evaluated batch bind resources", identity, e);
		}
	}

	private static final class Chunk implements AutoCloseable {
		final List<EvaluatedSql> inputs = new ArrayList<>();

		@Override
		public void close() throws IOException {
			IOException failure = null;
			for (final EvaluatedSql input : inputs) {
				try {
					input.close();
				} catch (final IOException e) {
					if (failure == null) {
						failure = e;
					} else {
						failure.addSuppressed(e);
					}
				}
			}
			if (failure != null) {
				throw failure;
			}
		}
	}
}
