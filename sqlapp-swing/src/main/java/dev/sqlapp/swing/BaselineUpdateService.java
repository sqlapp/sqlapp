/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Makes the present state of a database the new baseline of a project. */
final class BaselineUpdateService {
	/** Schema XML of one level; the files can be missing. */
	record ProjectFiles(Path folder, Path baseline, Path latest, Path design, Path renames) {
	}

	/**
	 * An export that can become the baseline.
	 *
	 * @param fingerprint hash of the reviewed export
	 * @param statements  SQL statements from the export to the design, or -1 when
	 *                    they cannot be determined
	 * @param text        these statements, or the reason
	 */
	record Review(ProjectFiles files, String fingerprint, int statements, String text) {
		String summary() {
			return statements < 0 ? "The export could not be compared with the design."
					: statements == 0 ? "The design has no SQL changes from the database."
							: statements + (statements == 1 ? " SQL statement leads" : " SQL statements lead")
									+ " from the database to the design. Some databases change types and defaults,"
									+ " so this does not have to be an error.";
		}
	}

	/** Replaces {@code latest}. The baseline stays. */
	Review export(final ProjectFiles files, final PlanningJdbc.Spec connection, final char[] password,
			final String historyTable) throws IOException {
		try {
			final List<Path> references = new ArrayList<>();
			for (final Path file : List.of(files.design(), files.baseline()))
				if (Files.isRegularFile(file))
					references.add(file);
			if (references.isEmpty())
				throw new IllegalArgumentException("The project has neither a design nor a baseline of this name.");
			try {
				new SchemaExportService().export(connection, password, references, historyTable, files.latest());
			} catch (final RuntimeException e) {
				throw new IOException(
						SecretRedaction.redact(EditorStatusPanel.failureDetails(e), connection, password));
			}
		} finally {
			Arrays.fill(password, '\0');
		}
		final String fingerprint = SchemaXmlInput.fingerprint(Files.readAllBytes(files.latest()));
		if (!Files.isRegularFile(files.design()))
			return new Review(files, fingerprint, -1, "The project has no design of this name.");
		try {
			final var result = new SchemaComparisonService()
					.inspect(new SchemaComparisonService.Request(files.latest(), files.design(),
							Files.isRegularFile(files.renames()) ? files.renames() : null, true));
			return new Review(files, fingerprint, result.statements(), result.review());
		} catch (final IOException | RuntimeException e) {
			return new Review(files, fingerprint, -1,
					Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
		}
	}

	/** Replaces the baseline with the reviewed export. */
	void replaceBaseline(final Review review) throws IOException {
		final Path latest = review.files().latest();
		if (!review.fingerprint().equals(SchemaXmlInput.fingerprint(Files.readAllBytes(latest))))
			throw new IOException(latest + " changed after the review. Update the baseline again.");
		SchemaExportService.replace(latest, review.files().baseline());
	}
}
