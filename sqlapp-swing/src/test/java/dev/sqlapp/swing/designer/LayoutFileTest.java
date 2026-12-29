/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.swing.designer.LayoutFile.Position;

class LayoutFileTest {
	@TempDir
	Path directory;

	@Test
	void namesSurviveAndTheOrderDoesNotDependOnTheInput() throws Exception {
		final Map<TableKey, Position> positions = new LinkedHashMap<>();
		positions.put(new TableKey("c", "S", "顧客"), new Position(-5, 10));
		for (final String name : List.of("true", "001", "null", "a: b", "~", "#x", " lead", "1e3", "Z"))
			positions.put(new TableKey(null, null, name), new Position(1, 2));
		final Path file = directory.resolve("a.layout.yaml");
		final String hash = LayoutFile.write(file, positions);
		final var content = LayoutFile.read(file);
		assertEquals(positions, content.positions());
		assertEquals(hash, content.fingerprint());
		assertEquals(hash, DesignerFiles.fingerprint(file));
		final Map<TableKey, Position> reversed = new LinkedHashMap<>();
		List.copyOf(positions.keySet()).reversed().forEach(key -> reversed.put(key, positions.get(key)));
		final String text = Files.readString(file);
		assertTrue(text.contains("  name: 顧客\n  x: -5\n  y: 10\n"), text);
		LayoutFile.write(file, reversed);
		assertEquals(text, Files.readString(file));
		try (var files = Files.list(directory)) {
			assertEquals(1, files.count(), "no temporary file remains");
		}
	}

	@Test
	void aMissingFileIsEmptyAndTheNameFollowsTheSchema() throws Exception {
		final var content = LayoutFile.read(directory.resolve("none.yaml"));
		assertTrue(content.positions().isEmpty());
		assertNull(content.fingerprint());
		assertEquals("catalog.layout.yaml", LayoutFile.of(Path.of("x", "catalog.xml")).getFileName().toString());
	}

	@Test
	void everyErrorIsReported() throws Exception {
		final Path file = Files.writeString(directory.resolve("bad.yaml"), """
				formatVersion: 2
				extra: 1
				tables:
				  - {name: A, x: 1, y: 2}
				  - {name: A, x: 1, y: 2}
				  - {name: B, x: 1.5, y: 2}
				  - {x: 1, y: 2, z: 3}
				""");
		final String message = assertThrows(IOException.class, () -> LayoutFile.read(file)).getMessage();
		for (final String expected : List.of("formatVersion", "extra: unknown key", "tables[1]: the table is listed twice",
				"tables[2]: x and y", "tables[3].z: unknown key", "tables[3].name: required"))
			assertTrue(message.contains(expected), expected + " in " + message);
		Files.writeString(file, "tables: [");
		assertThrows(IOException.class, () -> LayoutFile.read(file));
	}
}
