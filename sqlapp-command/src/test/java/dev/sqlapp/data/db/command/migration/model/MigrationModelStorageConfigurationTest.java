/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.db.command.exceptions.CommandException;

class MigrationModelStorageConfigurationTest {
	@TempDir
	Path directory;

	private MigrationModel read(String storage) throws Exception {
		var file = directory.resolve("models.yaml");
		Files.writeString(file,
				"models:\n  - name: fact\n    materialized: table\n    query: SELECT 1 AS id\n" + storage);
		return new MigrationModelConfigurationResolver().resolve(file.toFile()).plan().models().getFirst();
	}

	@Test
	void defaultsAndExplicitStorageAreResolved() throws Exception {
		assertEquals(MigrationModel.Storage.DEFAULT, read("").storage());
		assertEquals(MigrationModel.Storage.ROWSTORE, read("    storage: rowstore\n").storage());
		assertEquals(MigrationModel.Storage.COLUMNSTORE, read("    storage: CoLuMnStOrE\n").storage());
	}

	@Test
	void unknownStorageFailsClearly() {
		var failure = assertThrows(CommandException.class, () -> read("    storage: column\n"));
		assertTrue(failure.getMessage().contains("storage"), failure.getMessage());
	}
}
