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

import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AbstractJarHandlerTest {

	@Test
	void concurrentSearchOnSameJarUrlDoesNotCloseSharedJarFile(@TempDir final Path tempDir) throws Exception {
		final Path jarPath = tempDir.resolve("sample.jar");
		try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
			jos.putNextEntry(new JarEntry("sample/pkg/"));
			jos.closeEntry();
			for (int i = 0; i < 20; i++) {
				jos.putNextEntry(new JarEntry("sample/pkg/Item" + i + ".txt"));
				jos.write(("item-" + i).getBytes());
				jos.closeEntry();
			}
		}

		final URL jarUrl = URI.create("jar:" + jarPath.toUri() + "!/sample/pkg").toURL();
		final AbstractJarHandler<String, String> handler = new AbstractJarHandler<>(
				AbstractJarHandlerTest.class.getClassLoader(), s -> true) {
			@Override
			protected void handleJarEntry(final JarEntry jarEntry, final String packageNameAsResourceName,
					final boolean recursive, final List<String> resources) {
				if (jarEntry.getName().startsWith(packageNameAsResourceName)) {
					resources.add(jarEntry.getName());
				}
			}
		};

		final int threads = 8;
		final ExecutorService executor = Executors.newFixedThreadPool(threads);
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		try {
			final List<Future<Integer>> futures = new ArrayList<>(threads);
			for (int i = 0; i < threads; i++) {
				futures.add(executor.submit(() -> {
					barrier.await();
					int lastSize = 0;
					for (int round = 0; round < 30; round++) {
						lastSize = handler.search("sample.pkg", jarUrl, true).size();
						assertEquals(20, lastSize);
					}
					return lastSize;
				}));
			}
			for (final Future<Integer> future : futures) {
				assertEquals(20, future.get());
			}
		} finally {
			executor.shutdownNow();
		}
	}
}
