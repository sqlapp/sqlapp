/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.sqlapp.data.db.command.GenerateDiffSqlCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.DbCommonObject;

/**
 * Offline adapter; Swing and JDBC execution are deliberately kept outside it.
 */
final class SchemaComparisonService {

	/**
	 * @param renames     rename declarations, or {@code null} for none
	 * @param withoutRows whether row data in the files is left out
	 */
	record Request(Path original, Path target, Path renames, boolean withoutRows) {
	}

	/** @param renames protected as an input file, or {@code null} */
	record Result(Path original, Path target, Path renames, String review, String sqlDraft, int statements) {
		Result(final Path original, final Path target, final String review, final String sqlDraft,
				final int statements) {
			this(original, target, null, review, sqlDraft, statements);
		}
	}

	/** The files have row data, which the comparison does not cover. */
	static final class RowDataException extends IllegalArgumentException {
		private static final long serialVersionUID = 1L;

		RowDataException(final Path file) {
			super("Use Schema XML without row data: " + file);
		}
	}

	private record Input(Path file, DbCommonObject<?> root, String fingerprint) {
	}

	String compare(final Path original, final Path target) throws IOException {
		return inspect(original, target).review();
	}

	Result inspect(final Path original, final Path target) throws IOException {
		return inspect(new Request(original, target, null, false));
	}

	Result inspect(final Request request) throws IOException {
		final var beforeInput = read(request.original(), request.withoutRows());
		final var afterInput = read(request.target(), request.withoutRows());
		final DbCommonObject<?> before = beforeInput.root();
		final DbCommonObject<?> after = afterInput.root();
		if (before.getClass() != after.getClass())
			throw new IllegalArgumentException(
					"One file has a Catalog and the other a single Schema. Use files with the same root.");
		final Dialect dialect = SchemaUtils.getDialect(after);
		if (productName(after) == null || dialect == null || dialect.getClass() == Dialect.class) {
			throw new IllegalArgumentException("Target Schema must identify a supported database product and version.");
		}
		if (!java.util.Objects.equals(productName(before), productName(after))) {
			throw new IllegalArgumentException("Use Schemas from the same database product for a Schema comparison.");
		}
		final var command = new GenerateDiffSqlCommand();
		command.setOriginal(before);
		command.setTarget(after);
		String renamesFingerprint = null;
		if (request.renames() != null) {
			if (!Files.isRegularFile(request.renames()) || !Files.isReadable(request.renames()))
				throw new IllegalArgumentException("Select a readable rename file: " + request.renames());
			renamesFingerprint = SchemaXmlInput.fingerprint(Files.readAllBytes(request.renames()));
			command.setRenameDetection(RenameDetection.EXPLICIT);
			command.setRenamesFile(request.renames().toFile());
		}
		command.run();
		final var notes = new StringBuilder();
		command.getTableRenames().warnings()
				.forEach(warning -> notes.append(comment(warning.code() + ": " + warning.message())));
		command.getColumnRenameCheck().warnings()
				.forEach(warning -> notes.append(comment(warning.code() + ": " + warning.message())));
		if (request.withoutRows())
			notes.append("-- Row data in the files was left out.\n");
		if (!notes.isEmpty())
			notes.append('\n');
		final var text = new StringBuilder("-- sqlapp Schema comparison: review only\n"
				+ "-- Statement delimiters and execution policies must be reviewed before use.\n\n" + notes);
		for (final var operation : command.getSqlOperations()) {
			if (operation.getSqlText() != null && !operation.getSqlText().isBlank()) {
				text.append(operation.getSqlText()).append("\n\n");
			}
		}
		if (command.getSqlOperations().isEmpty()) {
			text.append("-- No Schema changes.\n");
		}
		final var writer = new java.io.StringWriter();
		writer.write("-- sqlapp Schema migration SQL draft\n"
				+ "-- Review destructive changes, delimiters, transactions and rollback before use.\n" + "-- Before: "
				+ beforeInput.fingerprint() + "\n-- After: " + afterInput.fingerprint()
				+ (renamesFingerprint == null ? "" : "\n-- Renames: " + renamesFingerprint) + "\n\n" + notes);
		final var operations = command.getSqlOperations().stream().filter(operation -> operation.getSqlText() != null)
				.toList();
		for (final var operation : operations) {
			final String sql = operation.getSqlText();
			if (sql.isBlank() || operation.getSqlType() != null && !operation.getSqlType().isSql()) {
				writer.write(sql + "\n");
				continue;
			}
			// Serialize the factory's SQL using the dialect's delimiter policy.
			// The generic WriterSqlExecutor always appends ';', even for custom delimiters.
			final var delimiter = dialect.getSqlScriptSyntax().createSqlDelimiter(sql);
			final String start = delimiter.getStartStatementTerminator();
			final String terminator = delimiter.getTerminator() == null || delimiter.getTerminator().isBlank() ? ";"
					: delimiter.getTerminator();
			final String end = delimiter.getEndStatementTerminator();
			if (start != null && !start.isBlank())
				writer.write(start + "\n");
			writer.write(sql + "\n" + terminator.stripTrailing() + "\n");
			if (end != null && !end.isBlank() && !end.strip().equals(terminator.strip())) {
				writer.write(end + "\n");
			}
			writer.write("\n");
		}
		final int statements = (int) operations.stream().filter(operation -> !operation.getSqlText().isBlank()
				&& (operation.getSqlType() == null || operation.getSqlType().isSql())).count();
		if (statements == 0)
			writer.write("-- No Schema changes.\n");
		return new Result(beforeInput.file(), afterInput.file(), request.renames(), text.toString(), writer.toString(), statements);
	}

	void save(final Result result, final Path destination, final boolean sqlDraft) throws IOException {
		java.util.Objects.requireNonNull(result, "result");
		if (sqlDraft && (destination == null || destination.getFileName() == null
				|| !destination.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".sql"))) {
			throw new IllegalArgumentException("Choose a .sql file for the migration SQL draft.");
		}
		if (sqlDraft && result.statements() == 0) {
			throw new IllegalArgumentException("No SQL statements are available to save.");
		}
		final var inputs = new java.util.ArrayList<>(java.util.List.of(result.original(), result.target()));
		if (result.renames() != null)
			inputs.add(result.renames());
		new ReviewFileWriter().write(destination, sqlDraft ? result.sqlDraft() : result.review(), inputs);
	}

	static String defaultSqlDraftName() {
		return java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"))
				+ "_schema_migration_draft.sql";
	}

	Path migrationDirectory(final Result result, final Path savedDraft) throws IOException {
		java.util.Objects.requireNonNull(result, "result");
		if (savedDraft == null || !Files.isRegularFile(savedDraft) || !Files.isReadable(savedDraft)) {
			throw new IllegalArgumentException("Save the SQL draft before selecting its migration directory.");
		}
		final Path file = savedDraft.toAbsolutePath().normalize();
		if (!java.util.Arrays.equals(Files.readAllBytes(file),
				result.sqlDraft().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
			throw new IllegalArgumentException(
					"Saved SQL draft changed. Review and save the displayed draft again before selecting its directory.");
		}
		final var handler = new dev.sqlapp.data.db.command.migration.schema.DbVersionFileHandler();
		handler.setUpSqlDirectory(file.getParent().toFile());
		final boolean recognized;
		try {
			recognized = handler.read().stream()
					.anyMatch(sql -> sql.getUpSqlFile().toPath().toAbsolutePath().normalize().equals(file));
		} catch (final NumberFormatException exception) {
			throw new IllegalArgumentException(
					"A SQL filename version exceeds the supported non-negative Java long range. Rename it before selecting this directory.",
					exception);
		}
		if (!recognized) {
			throw new IllegalArgumentException(
					"Save the draft as <numeric version>_<description>.sql, for example 1_create_customer.sql. The version must fit a non-negative Java long.");
		}
		return file.getParent();
	}

	private static String productName(final DbCommonObject<?> root) {
		return root instanceof Catalog catalog ? catalog.getProductName() : ((Schema) root).getProductName();
	}

	private static String comment(final String text) {
		return "-- " + text.replaceAll("\\R", " ") + "\n";
	}

	private Input read(final Path file, final boolean withoutRows) throws IOException {
		final var input = SchemaXmlInput.read(file);
		final java.util.List<Schema> schemas;
		if (input.root() instanceof Catalog catalog)
			schemas = catalog.getSchemas();
		else if (input.root() instanceof Schema schema)
			schemas = java.util.List.of(schema);
		else
			throw new IllegalArgumentException("Select XML with a Catalog or Schema root: " + file);
		for (final Schema schema : schemas) {
			for (final var table : schema.getTables()) {
				if (table.getRows().isEmpty())
					continue;
				if (!withoutRows)
					throw new RowDataException(file);
				table.getRows().clear();
			}
		}
		return new Input(input.file(), input.root(), input.fingerprint());
	}
}
