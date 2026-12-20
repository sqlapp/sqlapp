/* Copyright (C) 2026 Tatsuo Satoh */
package com.sqlapp.data.schemas.rowiterator;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Parquet entry points on a class path without sqlapp-parquet. */
class ParquetMissingLibrariesTest {

	@Test
	void librariesAreAvailableToTheOtherTests() {
		assertDoesNotThrow(ParquetTableIO::requireAvailable);
	}

	@Test
	void everyEntryPointNamesTheMissingArtifact() throws Exception {
		final List<URL> urls = new ArrayList<>();
		for (final String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
			final String name = new File(entry).getName();
			if (!name.startsWith("parquet-") && !name.startsWith("hadoop-")) {
				urls.add(new File(entry).toURI().toURL());
			}
		}
		try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
			final String base = "com.sqlapp.data.schemas.rowiterator.";
			final Class<?> format = loader.loadClass(base + "DataFormat");
			final Object parquet = format.getMethod("valueOf", String.class).invoke(null, "PARQUET");
			final Class<?> table = loader.loadClass("com.sqlapp.data.schemas.Table");
			final Path path = Path.of("items.parquet");
			assertMissing(() -> format.getMethod("createMapIterable", Path.class).invoke(parquet, path));
			assertMissing(() -> format.getMethod("createMapIterable", File.class).invoke(parquet, path.toFile()));
			assertMissing(() -> format.getMethod("createRowIteratorHandler", Path.class).invoke(parquet, path));
			assertMissing(() -> loader.loadClass(base + "ParquetTableIO").getMethod("write", Path.class, table)
					.invoke(null, path, table.getConstructor().newInstance()));
		}
	}

	private static void assertMissing(final org.junit.jupiter.api.function.Executable executable) {
		final Throwable cause = assertThrows(InvocationTargetException.class, executable).getCause();
		assertInstanceOf(IllegalStateException.class, cause);
		assertTrue(cause.getMessage().contains("com.sqlapp:sqlapp-parquet"), cause.getMessage());
	}
}
