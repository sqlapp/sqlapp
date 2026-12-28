/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/**
 * Compiles in-memory sources using the test's Java 25 compiler; only test
 * bytecode is written.
 */
final class EntityGenerationCompiler {
	private EntityGenerationCompiler() {
	}

	static URLClassLoader compile(final EntityGenerationResult result, final Path output, final String... extra)
			throws Exception {
		final List<JavaFileObject> units = new ArrayList<>();
		for (final var source : result.sources())
			units.add(unit(source.relativePath(), source.source()));
		for (int i = 0; i < extra.length; i += 2)
			units.add(unit(extra[i], extra[i + 1]));
		return compileUnits(units, output);
	}

	static URLClassLoader compileUnits(final List<JavaFileObject> units, final Path output) throws Exception {
		assertEquals(25, Runtime.version().feature());
		Files.createDirectories(output);
		final var compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull(compiler);
		final var diagnostics = new DiagnosticCollector<JavaFileObject>();
		try (final var manager = compiler.getStandardFileManager(diagnostics, java.util.Locale.ROOT,
				java.nio.charset.StandardCharsets.UTF_8)) {
			manager.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(output));
			final LinkedHashSet<String> cp = new LinkedHashSet<>(
					List.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)));
			for (ClassLoader loader = EntityGenerationCompiler.class.getClassLoader(); loader != null; loader = loader
					.getParent())
				if (loader instanceof URLClassLoader urls)
					for (final var url : urls.getURLs())
						if (url.getProtocol().equals("file"))
							cp.add(Path.of(url.toURI()).toString());
			for (final Class<?> type : List.of(DbColumn.class, dev.sqlapp.data.db.datatype.DataType.class))
				cp.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
			final boolean success = compiler
					.getTask(null, manager, diagnostics, List.of("--release", "25", "-proc:none", "-encoding", "UTF-8",
							"-classpath", String.join(java.io.File.pathSeparator, cp)), null, units)
					.call();
			assertTrue(success, diagnostics.getDiagnostics().toString());
		}
		return new URLClassLoader(new java.net.URL[] { output.toUri().toURL() },
				EntityGenerationCompiler.class.getClassLoader());
	}

	static JavaFileObject unit(final String path, final String text) {
		return new SimpleJavaFileObject(URI.create("string:///" + path), JavaFileObject.Kind.SOURCE) {
			@Override
			public CharSequence getCharContent(final boolean ignoreEncodingErrors) {
				return text;
			}
		};
	}
}
