/* Copyright (C) 2026 Tatsuo Satoh */
package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.data.schemas.rowiterator.FileRowIteratorFactory;

class ParquetDataTaskTest {
	@TempDir
	Path directory;

	@Test
	void convertsWithExistingOutputFileTypeProperty() throws Exception {
		Path input = Files.createDirectory(directory.resolve("input"));
		Files.writeString(input.resolve("items.json"), "[{\"ID\":42}]");
		Path output = directory.resolve("output");
		var project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build();
		var task = project.getTasks().register("toParquet", ConvertDataTask.class).get();
		task.getDirectory().set(input.toFile());
		task.getOutputDirectory().set(output.toFile());
		task.getOutputFileType().set("PARQUET");
		task.getRecursive().set(false);
		task.getRemoveOriginalFile().set(false);
		task.exec();
		assertEquals(DataFormat.PARQUET, task.internalCommand().getOutputFileType());
		Path file = output.resolve("input/items.parquet");
		assertTrue(Files.isRegularFile(file));
		assertTrue(Files.isRegularFile(input.resolve("items.json")));
		var table = new Table("items");
		table.setRowIteratorHandler(FileRowIteratorFactory.create(file));
		var rows = table.getRows().iterator();
		assertTrue(rows.hasNext());
		assertEquals(42, ((Number) rows.next().get("ID")).intValue());
		assertFalse(rows.hasNext());
	}
}
