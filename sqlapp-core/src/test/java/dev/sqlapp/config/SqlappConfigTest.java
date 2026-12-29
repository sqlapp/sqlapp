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

package dev.sqlapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.sql.DefaultSqlExecutor;
import dev.sqlapp.data.db.sql.SqlExecutor;
import dev.sqlapp.jdbc.DataSourceConnectionUtils;

class SqlappConfigTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	@Test
	void builtInDefaultsAndResetWork() {
		final SqlappConfig builtIn = SqlappConfig.getDefault();
		assertSame(Converters.standard(), builtIn.getConverters());
		assertNull(builtIn.getLocale());
		assertEquals(Locale.getDefault(), builtIn.getEffectiveLocale());

		final SqlappConfig custom = SqlappConfig.builder()
				.converters(Converters::toIsoDateFormat)
				.locale(Locale.JAPAN)
				.build();
		SqlappConfig.setDefault(custom);
		assertSame(custom, SqlappConfig.getDefault());
		assertTrue(SqlappConfig.getDefault().getConverters().isFrozen());
		assertEquals("2026-12-29T10:15:30",
				SqlappConfig.getDefault().getConverters().convertString(LocalDateTime.of(2026, 12, 29, 10, 15, 30)));
		assertEquals(Locale.JAPAN, SqlappConfig.getDefault().getEffectiveLocale());

		SqlappConfig.resetDefault();
		assertSame(Converters.standard(), SqlappConfig.getDefault().getConverters());
		assertNull(SqlappConfig.getDefault().getLocale());
	}

	@Test
	void builderRejectsUnfrozenConvertersAndToBuilderPreservesFields() {
		final Converters mutable = new Converters();
		assertThrows(IllegalArgumentException.class, () -> SqlappConfig.builder().converters(mutable));

		mutable.toIsoDateFormat().freeze();
		final SqlExecutor customExecutor = operations -> {
		};

		final SqlappConfig first = SqlappConfig.builder()
				.converters(mutable)
				.sqlExecutor(customExecutor)
				.locale(Locale.GERMAN)
				.build();

		final SqlappConfig second = first.toBuilder()
				.locale(Locale.FRENCH)
				.build();

		assertSame(mutable, second.getConverters());
		assertSame(customExecutor, second.getSqlExecutor());
		assertEquals(Locale.FRENCH, second.getLocale());
		assertSame(first.getCommitHandler(), second.getCommitHandler());
	}

	@Test
	void dataSourceConnectionUtilsAndDefaultSqlExecutorDelegateToSqlappConfig() throws Exception {
		final AtomicInteger getCount = new AtomicInteger();
		final AtomicInteger releaseCount = new AtomicInteger();
		final AtomicInteger closeCount = new AtomicInteger();
		final AtomicInteger errorCount = new AtomicInteger();

		final Connection dummyConnection = (Connection) Proxy.newProxyInstance(
				Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class },
				(proxy, method, args) -> null);
		final DataSource dummyDataSource = (DataSource) Proxy.newProxyInstance(
				DataSource.class.getClassLoader(),
				new Class<?>[] { DataSource.class },
				(proxy, method, args) -> null);

		final SqlExecutor customExecutor = operations -> {
		};

		SqlappConfig.setDefault(SqlappConfig.builder()
				.sqlExecutor(customExecutor)
				.getConnectionHandler(ds -> {
					getCount.incrementAndGet();
					return dummyConnection;
				})
				.releaseConnectionHandler((ds, conn) -> releaseCount.incrementAndGet())
				.releaseConnectionAndCloseDataSourceHandler((ds, conn) -> closeCount.incrementAndGet())
				.connectionExceptionHandler((ex, conn) -> errorCount.incrementAndGet())
				.build());

		assertSame(customExecutor, DefaultSqlExecutor.getInstance());
		assertSame(dummyConnection, DataSourceConnectionUtils.get(dummyDataSource));
		DataSourceConnectionUtils.releaseConnection(dummyDataSource, dummyConnection);
		DataSourceConnectionUtils.releaseConnectionAndCloseDataSource(dummyDataSource, dummyConnection);
		DataSourceConnectionUtils.execute(dummyDataSource, conn -> {
			throw new IllegalStateException("boom");
		});

		assertEquals(2, getCount.get());
		assertEquals(2, releaseCount.get());
		assertEquals(1, closeCount.get());
		assertEquals(1, errorCount.get());
	}
}
