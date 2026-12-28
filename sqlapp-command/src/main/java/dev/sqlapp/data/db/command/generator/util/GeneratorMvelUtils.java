/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator.util;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import dev.sqlapp.iterable.CombinedFileIterable;
import dev.sqlapp.iterable.FileIterables;
import dev.sqlapp.iterable.MapIterable;
import dev.sqlapp.util.iterator.Iterators;

public final class GeneratorMvelUtils {

	private static final ThreadLocal<Path> ALLOWED_DATA_DIRECTORY = new ThreadLocal<>();

	/**
	 * Restricts {@code fileIterator} and {@code fileIteratorRecursive} on the
	 * current thread to paths inside {@code directory}. Pass {@code null} to clear
	 * the restriction. Returns the previous value so callers can restore it in a
	 * {@code finally} block.
	 */
	public static Path setAllowedDataDirectory(final Path directory) {
		final Path previous = ALLOWED_DATA_DIRECTORY.get();
		if (directory == null) {
			ALLOWED_DATA_DIRECTORY.remove();
		} else {
			ALLOWED_DATA_DIRECTORY.set(directory.toAbsolutePath().normalize());
		}
		return previous;
	}

	public static Path getAllowedDataDirectory() {
		return ALLOWED_DATA_DIRECTORY.get();
	}

	public static Iterable<Map<String, Object>> iterator(long iterate) {
		return new CountedIterable(iterate);
	}

	/**
	 * The built-in finite range can report its size without traversing generated
	 * rows.
	 */
	public static final class CountedIterable extends MapIterable {
		private final long size;

		private CountedIterable(long size) {
			super(Iterators.range(size));
			this.size = size;
		}

		public long size() {
			return size;
		}
	}

	public static Iterable<Map<String, Object>> fileIterator(Object path) {
		return fileIterator(path, false, null);
	}

	public static Iterable<Map<String, Object>> fileIterator(Object path, String filterExpression) {
		return fileIterator(path, false, filterExpression);
	}

	public static Iterable<Map<String, Object>> fileIteratorRecursive(Object path) {
		return fileIterator(path, true, null);
	}

	public static Iterable<Map<String, Object>> fileIteratorRecursive(Object path, String filterExpression) {
		return fileIterator(path, true, filterExpression);
	}

	private static Iterable<Map<String, Object>> fileIterator(final Object path, final boolean recursive,
			final String filterExpression) {
		final List<Iterable<Map<String, Object>>> iterables;
		if (path instanceof Path value) {
			iterables = read(value, recursive, filterExpression);
		} else if (path instanceof File value) {
			iterables = read(value, recursive, filterExpression);
		} else if (path instanceof String value) {
			iterables = read(new File(value), recursive, filterExpression);
		} else {
			return iterator(0);
		}
		return new CombinedFileIterable<>(iterables);
	}

	private static List<Iterable<Map<String, Object>>> read(final File path, final boolean recursive,
			final String filterExpression) {
		validatePath(path.toPath());
		if (filterExpression == null) {
			return recursive ? FileIterables.readAllRecursiveAsMap(path, f -> true)
					: FileIterables.readAllAsMap(path, f -> true);
		}
		return recursive
				? FileIterables.readAllRecursiveAsMap(path, filterExpression,
						CachedMvelEvaluatorUtils.getCachedMvelEvaluator())
				: FileIterables.readAllAsMap(path, filterExpression, CachedMvelEvaluatorUtils.getCachedMvelEvaluator());
	}

	private static List<Iterable<Map<String, Object>>> read(final Path path, final boolean recursive,
			final String filterExpression) {
		validatePath(path);
		if (filterExpression == null) {
			return recursive ? FileIterables.readAllRecursiveAsMap(path, f -> true)
					: FileIterables.readAllAsMap(path, f -> true);
		}
		return recursive
				? FileIterables.readAllRecursiveAsMap(path, filterExpression,
						CachedMvelEvaluatorUtils.getCachedMvelEvaluator())
				: FileIterables.readAllAsMap(path, filterExpression, CachedMvelEvaluatorUtils.getCachedMvelEvaluator());
	}

	private static void validatePath(final Path path) {
		final Path allowedDir = ALLOWED_DATA_DIRECTORY.get();
		if (allowedDir != null) {
			final Path normalized = path.toAbsolutePath().normalize();
			if (!normalized.startsWith(allowedDir)) {
				throw new IllegalArgumentException(
						"Data path is outside allowedDataDirectory (" + allowedDir + "): " + path);
			}
			if (java.nio.file.Files.exists(normalized)) {
				try {
					final Path realAllowed = java.nio.file.Files.exists(allowedDir) ? allowedDir.toRealPath()
							: allowedDir;
					final Path realTarget = normalized.toRealPath();
					if (!realTarget.startsWith(realAllowed)) {
						throw new IllegalArgumentException(
								"Data path resolves outside allowedDataDirectory (" + realAllowed + "): " + path);
					}
				} catch (java.io.IOException e) {
					throw new IllegalArgumentException("Failed to resolve data path: " + path, e);
				}
			}
		}
		if (!java.nio.file.Files.exists(path)) {
			throw new IllegalArgumentException("Data path does not exist: " + path);
		}
		if (!java.nio.file.Files.isRegularFile(path)) {
			return;
		}
		if (!FileIterables.supports(path)) {
			throw new IllegalArgumentException("Unsupported data file format: " + path);
		}
	}

}
