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

package dev.sqlapp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.sql.AbstractCreateCatalogFactory;
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

class ThreadSafetyCacheTest {

	private static final class CustomCatalogFactory extends AbstractCreateCatalogFactory<AbstractSqlBuilder<?>> {
		@Override
		protected void initialize() {
			super.initialize();
			addCollectionOrder("customCollection");
		}

		Set<String> order() {
			return getCreateCollectionOrder();
		}
	}

	private static final class PlainCatalogFactory extends AbstractCreateCatalogFactory<AbstractSqlBuilder<?>> {
		Set<String> order() {
			return getCreateCollectionOrder();
		}
	}

	public static final class CloneableWithoutPublicClone implements Cloneable {
	}

	public static final class BeanWithCloneable {
		private CloneableWithoutPublicClone value;

		public CloneableWithoutPublicClone getValue() {
			return value;
		}

		public void setValue(final CloneableWithoutPublicClone value) {
			this.value = value;
		}
	}

	@Test
	void createCatalogFactoryOrderIsPerInstance() {
		final CustomCatalogFactory custom = new CustomCatalogFactory();
		final PlainCatalogFactory plain = new PlainCatalogFactory();

		assertTrue(custom.order().contains("customCollection"));
		assertFalse(plain.order().contains("customCollection"));
	}

	@Test
	void schemaUtilsCreateInstanceIsCaseInsensitiveAndThreadSafe() throws Exception {
		runConcurrently(8, i -> {
			final Table table = SchemaUtils.createInstance(i % 2 == 0 ? "table" : "TABLE");
			assertNotNull(table);
			return table.getClass();
		});
		assertThrows(UnsupportedOperationException.class, () -> SchemaUtils.createInstance(null));
		assertThrows(UnsupportedOperationException.class, () -> SchemaUtils.createInstance("nonExistentObject"));
	}

	@Test
	void indexTypeParseIsCaseInsensitiveAndThreadSafe() throws Exception {
		runConcurrently(8, i -> {
			final String input = switch (i % 4) {
				case 0 -> "btree";
				case 1 -> "BTREE";
				case 2 -> "BTree";
				default -> "normal";
			};
			assertEquals(IndexType.BTree, IndexType.parse(input));
			return IndexType.parse(input);
		});
	}

	@Test
	void stringUtilsPascalToUnderscoreIsThreadSafe() throws Exception {
		runConcurrently(8, i -> {
			final String input = "SampleColumnName" + (i % 3);
			final String expected = "SAMPLE_COLUMN_NAME" + (i % 3);
			assertEquals(expected, StringUtils.pascalToUnderscore(input));
			return expected;
		});
	}

	@Test
	void commonUtilsIsAssignableFromMatchesJavaReflection() {
		assertTrue(CommonUtils.isAssignableFrom(Number.class, Integer.class));
		assertFalse(CommonUtils.isAssignableFrom(Integer.class, Number.class));
	}

	@Test
	void simpleBeanUtilsCloneHandlesNonPublicCloneConcurrently() throws Exception {
		runConcurrently(8, i -> {
			final BeanWithCloneable from = new BeanWithCloneable();
			final CloneableWithoutPublicClone value = new CloneableWithoutPublicClone();
			from.setValue(value);
			final BeanWithCloneable to = new BeanWithCloneable();
			SimpleBeanUtils.copyProperties(from, to);
			assertSame(value, to.getValue());
			return value;
		});
	}

	@Test
	void propertyUtilsDistinguishesDifferentPropertyFilesForSameClass() throws Exception {
		runConcurrently(8, i -> {
			final Locale locale = i % 2 == 0 ? Locale.ENGLISH : null;
			assertEquals("Char", PropertyUtils.getPropertyValue(CharacterSemantics.class, "CharacterSemantics",
					"Char.displayName", locale));
			assertEquals("Catalog",
					PropertyUtils.getPropertyValue(CharacterSemantics.class, "messages", "Catalog", locale));
			return "ok";
		});
	}

	@Test
	void enumUtilsGetDisplayNameIsThreadSafeWithNullAndNonNullLocales() throws Exception {
		runConcurrently(8, i -> {
			final Locale locale = switch (i % 3) {
				case 0 -> Locale.ENGLISH;
				case 1 -> Locale.JAPANESE;
				default -> null;
			};
			final String displayName = EnumUtils.getDisplayName(CharacterSemantics.Char, locale);
			assertNotNull(displayName);
			assertFalse(displayName.isEmpty());
			return displayName;
		});
	}

	private static <T> void runConcurrently(final int threads, final java.util.function.IntFunction<T> action)
			throws Exception {
		final ExecutorService executor = Executors.newFixedThreadPool(threads);
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		try {
			final List<Future<T>> futures = new ArrayList<>(threads);
			for (int i = 0; i < threads; i++) {
				final int index = i;
				final Callable<T> task = () -> {
					barrier.await();
					T result = null;
					for (int round = 0; round < 50; round++) {
						result = action.apply(index + round);
					}
					return result;
				};
				futures.add(executor.submit(task));
			}
			for (final Future<T> future : futures) {
				future.get();
			}
		} finally {
			executor.shutdownNow();
		}
	}
}
