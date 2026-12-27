/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Verifies that a single parsed {@link SqlNode} can be evaluated concurrently
 * from multiple threads without shared mutable state or data races.
 */
class TwoWaySqlConcurrencyTest {

	@Test
	void sharedParsedTemplateEvaluatesSafelyAcrossThreads() throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();
		final String sql = """
				SELECT id, name
				FROM orders
				WHERE tenant_id = /*tenantId*/0
				/*if includeStatus*/
				  AND status IN /*statuses*/('OPEN')
				/*else if fallbackStatus != null*/
				  AND status = /*fallbackStatus*/'CLOSED'
				/*else*/
				  AND status IS NOT NULL
				/*end*/
				/*for tag : tags*/
				  AND tag = /*tag*/'x'
				/*end*/
				""";
		final SqlNode shared = SqlParser.getInstance().parse(dialect, sql);

		final int threads = 8;
		final int iterationsPerThread = 200;
		final ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			final List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int threadId = t;
				tasks.add(() -> {
					for (int i = 0; i < iterationsPerThread; i++) {
						final int mode = (threadId + i) % 3;
						final int tenantId = threadId * 1000 + i;
						final ParametersContext ctx = new ParametersContext();
						final List<Object> expectedBinds;
						final String expectedStatusClause;
						ctx.put("tenantId", tenantId);
						if (mode == 0) {
							ctx.put("includeStatus", true);
							ctx.put("statuses", List.of("A" + threadId, "B" + i));
							ctx.put("tags", List.of("t1_" + threadId, "t2_" + i));
							expectedStatusClause = "AND status IN (?,?)";
							expectedBinds = List.of(tenantId, "A" + threadId, "B" + i, "t1_" + threadId, "t2_" + i);
						} else if (mode == 1) {
							ctx.put("includeStatus", false);
							ctx.put("fallbackStatus", "FB_" + threadId + "_" + i);
							ctx.put("tags", List.of("only_" + i));
							expectedStatusClause = "AND status = ?";
							expectedBinds = List.of(tenantId, "FB_" + threadId + "_" + i, "only_" + i);
						} else {
							ctx.put("includeStatus", false);
							ctx.put("tags", List.of());
							expectedStatusClause = "AND status IS NOT NULL";
							expectedBinds = List.of(tenantId);
						}
						final SqlParameterCollection result = shared.eval(ctx);
						final String normalized = result.getSql().replaceAll("\\s+", " ").trim();
						final List<Object> actualBinds = result.getBindParameters().stream()
								.flatMap(BindParameterHolder::stream)
								.map(BindParameter::getValue)
								.toList();
						assertEquals(expectedBinds, actualBinds);
						assertEquals(true, normalized.contains(expectedStatusClause), normalized);
					}
					return null;
				});
			}
			final List<Future<Void>> futures = pool.invokeAll(tasks);
			for (final Future<Void> f : futures) {
				f.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}
}
