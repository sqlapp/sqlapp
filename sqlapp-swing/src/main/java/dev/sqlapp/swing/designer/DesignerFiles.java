/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import dev.sqlapp.swing.SchemaXmlInput;

/** Reads and replaces the files of the designer. */
final class DesignerFiles {
	private DesignerFiles() {
	}

	/** @return the file beside a Schema XML file with another ending */
	static Path companion(final Path schemaXml, final String ending) {
		final String name = schemaXml.getFileName().toString();
		final int dot = name.lastIndexOf('.');
		return schemaXml.resolveSibling((dot > 0 ? name.substring(0, dot) : name) + ending);
	}

	/** @return the hash of the current file, or {@code null} when there is none */
	static String fingerprint(final Path file) throws IOException {
		return Files.exists(file) ? SchemaXmlInput.fingerprint(Files.readAllBytes(file)) : null;
	}

	/**
	 * Replaces the file only after the new content was written completely.
	 *
	 * @return the hash of the content
	 */
	static String write(final Path file, final byte[] bytes) throws IOException {
		final Path target = file.toAbsolutePath();
		Files.createDirectories(target.getParent());
		final Path temporary = Files.createTempFile(target.getParent(), ".sqlapp-designer-", ".tmp");
		try {
			Files.write(temporary, bytes);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (final AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
		return SchemaXmlInput.fingerprint(bytes);
	}
}
