/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
	 * @param withDown    whether the SQL back to the original is generated too
	 */
	record Request(Path original, Path target, Path renames, boolean withoutRows, boolean withDown) {
		Request(final Path original, final Path target, final Path renames, final boolean withoutRows) {
			this(original, target, renames, withoutRows, false);
		}
	}

	/**
	 * SQL from the target back to the original.
	 *
	 * @param problem why there is none, or {@code null}
	 */
	record Down(String sql, int statements, String problem) {
		boolean available() {
			return problem == null && statements > 0;
		}
	}

	/** Names of saved migration files; {@code down} is {@code null} without one. */
	record Saved(Path up, Path down) {
	}

	/**
	 * @param renames protected as an input file, or {@code null}
	 * @param inputs  hashes of the files that were compared, or {@code null}
	 * @param down    {@code null} when it was not requested
	 */
	record Result(Path original, Path target, Path renames, String review, String sqlDraft, int statements,
			List<String> inputs, Down down) {
		Result(final Path original, final Path target, final String review, final String sqlDraft,
				final int statements) {
			this(original, target, null, review, sqlDraft, statements, null, null);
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
		final var inputs = new java.util.ArrayList<>(List.of(beforeInput.fingerprint(), afterInput.fingerprint()));
		if (renamesFingerprint != null)
			inputs.add(renamesFingerprint);
		final String hashes = "-- Before: " + beforeInput.fingerprint() + "\n-- After: " + afterInput.fingerprint()
				+ (renamesFingerprint == null ? "" : "\n-- Renames: " + renamesFingerprint) + "\n\n";
		final Draft up = draft(command, dialect,
				"-- sqlapp Schema migration SQL draft\n"
						+ "-- Review destructive changes, delimiters, transactions and rollback before use.\n" + hashes
						+ notes);
		return new Result(beforeInput.file(), afterInput.file(), request.renames(), text.toString(), up.sql(),
				up.statements(), List.copyOf(inputs),
				request.withDown() && up.statements() > 0 ? down(request, inputs, dialect, hashes) : null);
	}

	private record Draft(String sql, int statements) {
	}

	/** A problem with the way back does not hide the SQL of the change itself. */
	private Down down(final Request request, final List<String> inputs, final Dialect dialect, final String hashes) {
		try {
			// Applying renames changes the models, so the files are read again.
			final var before = read(request.original(), request.withoutRows());
			final var after = read(request.target(), request.withoutRows());
			if (!inputs.subList(0, 2).equals(List.of(before.fingerprint(), after.fingerprint())))
				throw new IOException("A file changed during the comparison. Compare again.");
			final var command = new GenerateDiffSqlCommand();
			command.setOriginal(before.root());
			command.setTarget(after.root());
			if (request.renames() != null) {
				command.setRenameDetection(RenameDetection.EXPLICIT);
				command.setRenamesFile(request.renames().toFile());
			}
			command.swap();
			command.run();
			final Draft draft = draft(command, dialect,
					"-- sqlapp Schema migration down SQL draft\n"
							+ "-- Restores the structure, not the data that the change deleted. Review before use.\n"
							+ hashes);
			return new Down(draft.sql(), draft.statements(),
					draft.statements() == 0 ? "The way back needs no SQL statement." : null);
		} catch (final IOException | RuntimeException e) {
			return new Down("", 0, java.util.Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
		}
	}

	private static Draft draft(final GenerateDiffSqlCommand command, final Dialect dialect, final String header) {
		final var writer = new java.io.StringWriter();
		writer.write(header);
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
		return new Draft(writer.toString(), statements);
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

	/**
	 * Saves the SQL as a version of the migration. The up and the down file have the
	 * same name. Nothing is overwritten.
	 *
	 * @param down folder for the way back, or {@code null} for none
	 */
	Saved saveMigration(final Result result, final Path up, final Path down, final String description)
			throws IOException {
		if (result.statements() == 0)
			throw new IllegalArgumentException("No SQL statements are available to save.");
		checkInputs(result);
		final boolean withDown = down != null && result.down() != null && result.down().available();
		if (withDown && up.toAbsolutePath().normalize().equals(down.toAbsolutePath().normalize()))
			throw new IllegalArgumentException("The project uses one folder for up and down SQL: " + up);
		final String name = version(up, down) + "_" + fileDescription(description) + ".sql";
		Files.createDirectories(up);
		final Path upFile = up.resolve(name);
		Path downFile = null;
		if (withDown) {
			Files.createDirectories(down);
			// First, because a down file without its up file is never applied.
			downFile = create(down.resolve(name), result.down().sql());
		}
		try {
			create(upFile, result.sqlDraft());
		} catch (final IOException | RuntimeException e) {
			if (downFile != null)
				Files.deleteIfExists(downFile);
			throw e;
		}
		return new Saved(upFile, downFile);
	}

	private static Path create(final Path file, final String text) throws IOException {
		Files.createFile(file);
		try {
			return Files.writeString(file, text);
		} catch (final IOException e) {
			Files.deleteIfExists(file);
			throw e;
		}
	}

	private static void checkInputs(final Result result) throws IOException {
		if (result.inputs() == null)
			return;
		final var files = new java.util.ArrayList<>(List.of(result.original(), result.target()));
		if (result.renames() != null)
			files.add(result.renames());
		for (int i = 0; i < files.size(); i++)
			if (!Files.isRegularFile(files.get(i))
					|| !result.inputs().get(i).equals(SchemaXmlInput.fingerprint(Files.readAllBytes(files.get(i)))))
				throw new IllegalArgumentException(
						files.get(i).getFileName() + " changed after the comparison. Compare again before saving.");
	}

	/**
	 * A timestamp in seconds as in hand-written files. It is higher than every
	 * version in the folders, because a lower one is out of order.
	 */
	private static String version(final Path up, final Path down) throws IOException {
		long highest = 0;
		for (final Path folder : java.util.Arrays.asList(up, down)) {
			if (folder == null || !Files.isDirectory(folder))
				continue;
			try (var files = Files.list(folder)) {
				for (final Path file : files.toList()) {
					final var matcher = VERSION.matcher(file.getFileName().toString());
					if (matcher.matches())
						highest = Math.max(highest, Long.parseLong(matcher.group(1)));
				}
			}
		}
		final var now = java.time.LocalDateTime.now();
		for (final String pattern : List.of("yyyyMMddHHmmss", "yyyyMMddHHmmssSSS")) {
			final String version = now.format(java.time.format.DateTimeFormatter.ofPattern(pattern));
			if (Long.parseLong(version) > highest)
				return version;
		}
		return String.valueOf(Math.addExact(highest, 1));
	}

	private static final java.util.regex.Pattern VERSION = java.util.regex.Pattern.compile("([0-9]{1,18})_.*\\.sql");

	static String fileDescription(final String description) {
		final String name = description == null ? ""
				: description.strip().replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "_").replaceAll("^_+|_+$", "");
		if (name.isEmpty())
			throw new IllegalArgumentException("Enter a description for the file name, for example create_customer.");
		return name.length() > 100 ? name.substring(0, 100) : name;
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
