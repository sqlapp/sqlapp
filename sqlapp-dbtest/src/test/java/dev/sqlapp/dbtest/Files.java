/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.function.Supplier;

/** Puts data sets written by a test on the classpath. */
final class Files {
	private final Path directory;

	Files(final Path directory) {
		this.directory = directory;
	}

	String write(final String name, final String content) throws IOException {
		java.nio.file.Files.writeString(directory.resolve(name), content);
		return name;
	}

	<T> T use(final Supplier<T> work) {
		final Thread thread = Thread.currentThread();
		final ClassLoader previous = thread.getContextClassLoader();
		try (URLClassLoader loader = new URLClassLoader(new URL[] { directory.toUri().toURL() }, previous)) {
			thread.setContextClassLoader(loader);
			return work.get();
		} catch (final IOException e) {
			throw new java.io.UncheckedIOException(e);
		} finally {
			thread.setContextClassLoader(previous);
		}
	}
}
