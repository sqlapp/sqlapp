/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.db.datatype;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.util.TypeInformation;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;

class DbDataTypeCollectionConcurrencyTest {

	@Test
	void concurrentLookupsOnSharedDialectAreConsistent() throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final DbDataTypeCollection types = dialect.getDbDataTypes();
		assertNull(types.getDbType(null));
		assertFalse(types.matchTypeInformation(null, null).isPresent());

		final int threads = 12;
		final ExecutorService executor = Executors.newFixedThreadPool(threads);
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		try {
			final List<Future<Void>> futures = new ArrayList<>(threads);
			for (int i = 0; i < threads; i++) {
				final int worker = i;
				futures.add(executor.submit(() -> {
					barrier.await();
					for (int round = 0; round < 100; round++) {
						final int kind = (worker + round) % 5;
						switch (kind) {
							case 0 -> {
								final Optional<TypeInformation> info = types.matchTypeInformation("VARCHAR(100)", null);
								assertTrue(info.isPresent());
								assertEquals(DataType.VARCHAR, info.get().getDataType().orElseThrow());
							}
							case 1 -> {
								final Optional<TypeInformation> info = types.matchTypeInformation("VARCHAR", 64L);
								assertTrue(info.isPresent());
								assertEquals(DataType.VARCHAR, info.get().getDataType().orElseThrow());
							}
							case 2 -> {
								final Optional<TypeInformation> info = types.matchTypeInformation("INTEGER", null);
								assertTrue(info.isPresent());
								assertEquals(DataType.INT, info.get().getDataType().orElseThrow());
							}
							case 3 -> {
								final DbDataType<?> dt = types.getDbType(DataType.TIMESTAMP);
								assertNotNull(dt);
							}
							default -> {
								final Optional<TypeInformation> info = types.matchTypeInformation("UNKNOWN_TYPE_" + round,
										null);
								assertFalse(info.isPresent());
							}
						}
					}
					return null;
				}));
			}
			for (final Future<Void> future : futures) {
				future.get();
			}
		} finally {
			executor.shutdownNow();
		}
	}
}
