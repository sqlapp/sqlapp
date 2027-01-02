/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataConfigCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.generator.GeneratorConfigOverwriteMode;
import dev.sqlapp.data.db.command.generator.GeneratorLoadResult;
import dev.sqlapp.data.db.command.generator.GeneratorPreviewReport;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

/**
 * Runs the test data commands. Errors and messages are returned without the
 * password and the JDBC URL. Passwords are not cleared; the caller owns them.
 */
final class TestDataService {
	private static final String[] EXTENSIONS = { ".xlsx", ".yaml", ".yml", ".json", ".toml" };
	/** The only row expression that is understood without running it. */
	private static final Pattern ITERATOR = Pattern.compile("\\s*iterator\\(\\s*(\\d+)\\s*\\)\\s*");

	/** A table and one of its templates; the file is null without a template. */
	record Template(String schema, String table, Path file, String rows, String problem) {
		String name() {
			return schema == null || schema.isBlank() ? table : schema + "." + table;
		}
	}

	/**
	 * @param schemaFile    Schema XML, or null to read a database
	 * @param connection    database, or null
	 * @param currentSchema whether a database is read for the current schema only
	 */
	record Source(Path schemaFile, PlanningJdbc.Spec connection, boolean currentSchema, Path foreignKeys) {
	}

	/** Options of generation; null uses the default of the command. */
	record Options(Long randomSeed, String dataLocale, Long batchesPerCommit, int previewRows) {
		static final Options DEFAULT = new Options(null, null, null, 10);
	}

	/** @param failure null after a success */
	record Preview(GeneratorPreviewReport report, String failure) {
	}

	/** @param failure null after a success */
	record Load(GeneratorLoadResult result, String failure) {
	}

	/** @param backups files that replaced templates were copied to */
	record Created(List<Path> files, List<Path> backups) {
	}

	/**
	 * Lists the tables of the source and the templates of a folder. No expression of
	 * a template is run.
	 *
	 * @param source null for the templates only
	 * @param hidden names of tables that are only listed when they have a template
	 */
	List<Template> list(final Source source, final char[] password, final Path folder, final Set<String> hidden)
			throws IOException {
		final var templates = new ArrayList<Template>();
		if (folder != null && Files.isDirectory(folder)) {
			for (final Path file : templateFiles(folder))
				templates.add(template(file));
		}
		final var result = new ArrayList<Template>();
		for (final Table table : source == null ? List.<Table>of() : tables(source, password)) {
			final List<Template> own = templates.stream().filter(one -> matches(one, table)).toList();
			templates.removeAll(own);
			result.addAll(own);
			if (own.isEmpty() && hidden.stream().noneMatch(table.getName()::equalsIgnoreCase))
				result.add(new Template(table.getSchemaName(), table.getName(), null, null, null));
		}
		// Templates without a table in the source stay visible.
		result.addAll(templates);
		return result;
	}

	private static boolean matches(final Template template, final Table table) {
		return table.getName().equalsIgnoreCase(template.table()) && (template.schema() == null
				|| template.schema().isBlank() || table.getSchemaName() == null || table.getSchemaName().isBlank()
				|| template.schema().equalsIgnoreCase(table.getSchemaName()));
	}

	private static List<Path> templateFiles(final Path folder) throws IOException {
		try (Stream<Path> files = Files.list(folder)) {
			return files.filter(Files::isRegularFile).filter(file -> {
				final String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
				// Excel keeps a lock file while a workbook is open.
				return !name.startsWith("~$") && !name.startsWith(".") && Stream.of(EXTENSIONS).anyMatch(name::endsWith);
			}).sorted().toList();
		}
	}

	private static Template template(final Path file) {
		try {
			final TableGeneratorConfig config = new TableGeneratorConfigFactory().fromFile(file.toFile());
			if (config == null || config.getName() == null || config.getName().isBlank())
				return broken(file, "No table name in the template");
			return new Template(config.getSchemaName(), config.getName(), file, rows(config.getDataSourceExpression()),
					null);
		} catch (final RuntimeException e) {
			return broken(file, EditorStatusPanel.failureDetails(e));
		}
	}

	private static Template broken(final Path file, final String problem) {
		final String name = file.getFileName().toString();
		return new Template(null, name.substring(0, name.lastIndexOf('.')), file, null, problem);
	}

	static String rows(final String expression) {
		if (expression == null || expression.isBlank())
			return "0";
		final var matcher = ITERATOR.matcher(expression);
		return matcher.matches() ? matcher.group(1) : expression.strip();
	}

	private static List<Table> tables(final Source source, final char[] password) throws IOException {
		if (source.schemaFile() != null)
			return SchemaUtils.toTables(SchemaXmlInput.read(source.schemaFile()).root());
		final var command = new AbstractTableCommand() {
			private List<Table> tables = List.of();

			@Override
			protected void doRun() {
				execute(getDataSource(), connection -> tables = getTables(connection,
						PlanningJdbc.requireDialect(connection)));
			}
		};
		command.setOnlyCurrentSchema(source.currentSchema());
		return withDatabase(source.connection(), password, database -> {
			prepare(command, database);
			command.run();
			return command.tables;
		});
	}

	/**
	 * Creates Excel templates for the given tables.
	 *
	 * @param replace whether existing files are backed up and replaced; otherwise
	 *                they are kept
	 */
	Created createTemplates(final Source source, final char[] password, final Path folder, final List<Template> tables,
			final boolean replace, final int rows, final String dataLocale) throws IOException {
		final var written = new ArrayList<Path>();
		final Set<Path> before = new LinkedHashSet<>();
		if (Files.isDirectory(folder))
			try (Stream<Path> files = Files.list(folder)) {
				files.forEach(before::add);
			}
		final var command = new GenerateDataConfigCommand() {
			@Override
			protected void doRunAfter(final List<File> files) {
				files.forEach(file -> written.add(file.toPath()));
			}
		};
		command.setOutputDirectory(folder.toFile());
		command.setOverwriteMode(replace ? GeneratorConfigOverwriteMode.BACKUP : GeneratorConfigOverwriteMode.SKIP);
		command.setRowAmplificationFactor(table -> rows);
		command.setDataLocale(dataLocale);
		command.setIncludeTables(tables.stream().map(Template::name).toArray(String[]::new));
		command.setForeignKeyDefinitionDirectory(file(source.foreignKeys()));
		if (source.schemaFile() != null) {
			command.setTargetFile(source.schemaFile().toFile());
			quiet(command);
			command.run();
		} else {
			command.setOnlyCurrentSchema(source.currentSchema());
			withDatabase(source.connection(), password, database -> {
				prepare(command, database);
				command.run();
				return null;
			});
		}
		final var backups = new ArrayList<Path>();
		try (Stream<Path> files = Files.isDirectory(folder) ? Files.list(folder) : Stream.empty()) {
			files.filter(file -> file.getFileName().toString().endsWith(".bak") && !before.contains(file))
					.forEach(backups::add);
		}
		return new Created(written.stream().filter(file -> replace || !before.contains(file)).toList(), backups);
	}

	/** Generates a few rows without inserting. Rows before a failure are returned. */
	Preview preview(final Source source, final char[] password, final List<Template> templates,
			final Options options) {
		final var command = insertCommand(templates, options, source.foreignKeys());
		command.setPreview(true);
		command.setPreviewLimit(options.previewRows());
		try {
			if (source.schemaFile() != null) {
				command.setTargetFile(source.schemaFile().toFile());
				command.run();
			} else {
				withDatabase(source.connection(), password, database -> {
					selectSchemas(command, templates, source.currentSchema());
					prepare(command, database);
					command.run();
					return null;
				});
			}
			return new Preview(command.getPreviewReport(), null);
		} catch (final RuntimeException e) {
			return new Preview(command.getPreviewReport(), failure(e, source.connection(), password));
		}
	}

	/** Checks the templates against the database and counts the rows of a load. */
	Load plan(final Source source, final char[] password, final List<Template> templates, final Options options) {
		return run(source, password, templates, options, GenerateDataInsertCommand::plan, progress -> {
		});
	}

	/**
	 * Inserts the rows. The result is also returned after a failure.
	 *
	 * @param progress receives the source of the present state before the load starts
	 */
	Load load(final Source source, final char[] password, final List<Template> templates, final Options options,
			final Consumer<Supplier<GeneratorLoadResult>> progress) {
		return run(source, password, templates, options, GenerateDataInsertCommand::run, progress);
	}

	private Load run(final Source source, final char[] password, final List<Template> templates,
			final Options options, final Consumer<GenerateDataInsertCommand> action,
			final Consumer<Supplier<GeneratorLoadResult>> progress) {
		final var command = insertCommand(templates, options, source.foreignKeys());
		selectSchemas(command, templates, source.currentSchema());
		String failure = null;
		try {
			progress.accept(command::getLoadResult);
			withDatabase(source.connection(), password, database -> {
				prepare(command, database);
				action.accept(command);
				return null;
			});
		} catch (final RuntimeException e) {
			failure = failure(e, source.connection(), password);
		}
		return new Load(new GeneratorLoadResult(command.getLoadResult().entries().stream()
				.map(entry -> new GeneratorLoadResult.Entry(entry.schemaName(), entry.tableName(), entry.configFile(),
						entry.status(), entry.plannedRows(), entry.committedRows(),
						SecretRedaction.redact(entry.error(), source.connection(), password)))
				.toList()), failure);
	}

	/** Counts the present rows of the tables, also the ones from before a load. */
	Map<Template, Long> countRows(final Source source, final char[] password, final List<Template> tables) {
		final var result = new LinkedHashMap<Template, Long>();
		try {
			withDatabase(source.connection(), password, database -> {
				try (var connection = database.getConnection()) {
					final var dialect = PlanningJdbc.requireDialect(connection);
					for (final Template template : tables) {
						final var table = new Table(template.table());
						table.setSchemaName(template.schema());
						final var sql = dialect.createSqlBuilder();
						sql.setWithSchemaName(template.schema() != null && !template.schema().isBlank());
						sql.select();
						sql.space().count()._add("(*)").space().from().space().name(table);
						try (var statement = connection.createStatement();
								var rows = statement.executeQuery(sql.toString())) {
							rows.next();
							result.put(template, rows.getLong(1));
						}
					}
				} catch (final java.sql.SQLException e) {
					throw new IllegalStateException(e);
				}
				return null;
			});
		} catch (final RuntimeException e) {
			throw new IllegalStateException(failure(e, source.connection(), password));
		}
		return result;
	}

	private static GenerateDataInsertCommand insertCommand(final List<Template> templates, final Options options,
			final Path foreignKeys) {
		final var command = new GenerateDataInsertCommand();
		command.setFiles(templates.stream().map(template -> template.file().toFile()).toList());
		command.setRandomSeed(options.randomSeed());
		command.setDataLocale(options.dataLocale());
		if (options.batchesPerCommit() != null)
			command.setBatchesPerCommit(options.batchesPerCommit());
		command.setForeignKeyDefinitionDirectory(file(foreignKeys));
		quiet(command);
		return command;
	}

	/** Reads only the schemas that the templates name, when all of them name one. */
	private static void selectSchemas(final AbstractTableCommand command, final List<Template> templates,
			final boolean currentSchema) {
		if (templates.stream().anyMatch(one -> one.schema() == null || one.schema().isBlank())) {
			command.setOnlyCurrentSchema(currentSchema);
			return;
		}
		final Set<String> names = new LinkedHashSet<>();
		for (final Template template : templates) {
			// The command finds the table without regard to case.
			names.add(template.schema());
			names.add(template.schema().toUpperCase(Locale.ROOT));
			names.add(template.schema().toLowerCase(Locale.ROOT));
		}
		command.setIncludeSchemas(names.toArray(String[]::new));
	}

	private static File file(final Path path) {
		return path == null || !Files.isDirectory(path) ? null : path.toFile();
	}

	private static void prepare(final AbstractTableCommand command, final DataSource database) {
		command.setDataSource(database);
		command.setCloseDataSource(false);
		quiet(command);
	}

	private static void quiet(final dev.sqlapp.data.db.command.AbstractCommand command) {
		final var none = new PrintStream(OutputStream.nullOutputStream());
		command.setOut(none);
		command.setErr(none);
	}

	private interface DatabaseAction<T> {
		T run(DataSource database);
	}

	private static <T> T withDatabase(final PlanningJdbc.Spec connection, final char[] password,
			final DatabaseAction<T> action) {
		// The commands make the connection read-only where nothing is inserted.
		try (var pool = PlanningJdbc.openForExecution(Objects.requireNonNull(connection), password)) {
			return action.run(pool);
		}
	}

	static String failure(final Throwable failure, final PlanningJdbc.Spec connection, final char[] password) {
		final String details = EditorStatusPanel.failureDetails(failure);
		return connection == null ? details : SecretRedaction.redact(details, connection, password);
	}

	static void clear(final char[] password) {
		if (password != null)
			Arrays.fill(password, '\0');
	}
}
