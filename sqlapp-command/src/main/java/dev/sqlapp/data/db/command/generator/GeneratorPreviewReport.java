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

package dev.sqlapp.data.db.command.generator;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.util.JsonConverter;

/**
 * Structured snapshot of generator preview rows, schema diagnostics and notes.
 */
public record GeneratorPreviewReport(boolean offline, int previewLimit, Long randomSeed, String baseTime, int rowCount,
		int diagnosticCount, List<String> notes, List<RowEntry> rows, List<DiagnosticEntry> diagnostics) {

	public GeneratorPreviewReport {
		notes = notes == null ? List.of() : List.copyOf(notes);
		rows = rows == null ? List.of() : List.copyOf(rows);
		diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
	}

	public record RowEntry(String catalogName, String schemaName, String tableName, String configFile,
			long startRowIndex, long iterateIndex, Map<String, Object> values, Map<String, String> valueTypes) {
	}

	public record DiagnosticEntry(String catalogName, String schemaName, String tableName, String configFile,
			long startRowIndex, long iterateIndex, String columnName, String code, String message) {
	}

	public static GeneratorPreviewReport from(boolean offline, int previewLimit, Long randomSeed,
			LocalDateTime baseTime, List<String> notes, List<GeneratorPreviewRow> previewRows,
			List<GeneratorPreviewDiagnostic> previewDiagnostics) {
		final List<RowEntry> rowEntries = previewRows.stream()
				.map(r -> new RowEntry(r.catalogName(), r.schemaName(), r.tableName(),
						r.configFile() == null ? null : r.configFile().getPath(), r.startRowIndex(), r.iterateIndex(),
						r.values(), r.valueTypes()))
				.toList();
		final List<DiagnosticEntry> diagnosticEntries = previewDiagnostics.stream()
				.map(d -> new DiagnosticEntry(d.row().catalogName(), d.row().schemaName(), d.row().tableName(),
						d.row().configFile() == null ? null : d.row().configFile().getPath(), d.row().startRowIndex(),
						d.row().iterateIndex(), d.columnName(), d.code().name(), d.message()))
				.toList();
		return new GeneratorPreviewReport(offline, previewLimit, randomSeed,
				baseTime == null ? null : baseTime.toString(), rowEntries.size(), diagnosticEntries.size(), notes,
				rowEntries, diagnosticEntries);
	}

	/**
	 * Writes this report as UTF-8 YAML (for {@code .yaml}/{@code .yml}) or JSON
	 * (otherwise), using atomic file replacement where supported.
	 */
	public void write(File file) throws IOException {
		write(this, file);
	}

	static void write(Object report, File file) throws IOException {
		final Path target = file.toPath().toAbsolutePath().normalize();
		final Path parent = target.getParent();
		if (parent != null && !Files.exists(parent)) {
			Files.createDirectories(parent);
		}
		final String lower = file.getName().toLowerCase(Locale.ROOT);
		final DataFormat format = (lower.endsWith(".yaml") || lower.endsWith(".yml")) ? DataFormat.YAML
				: DataFormat.JSON;
		final JsonConverter converter = format.createJsonConverter();
		converter.setIndentOutput(true);
		final byte[] bytes = converter.toJsonString(report).getBytes(StandardCharsets.UTF_8);
		final Path temp = Files.createTempFile(parent, "." + file.getName() + ".", ".tmp");
		try {
			try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(temp))) {
				os.write(bytes);
			}
			try {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temp);
		}
	}
}
