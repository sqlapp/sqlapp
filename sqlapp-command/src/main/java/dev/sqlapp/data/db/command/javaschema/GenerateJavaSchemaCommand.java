/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaschema;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.db.command.AbstractCommand;
import dev.sqlapp.data.db.command.RenamesFile;
import dev.sqlapp.data.db.command.GenerateDiffSqlCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.WriterSqlExecutor;
import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.jdbc.client.BaselineProvenance;
import dev.sqlapp.jdbc.client.ManagedScope;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SchemaDeclarationException;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult;
import dev.sqlapp.jdbc.client.SchemaDrop;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compiles annotated Java classes to Schema XML and the SQL that changes the
 * baseline to it. No database is contacted and nothing is executed: review the
 * output, then apply the SQL as a versioned migration.
 * <p>
 * The output directory receives {@value #CANDIDATE_FILE}, {@value #SCOPE_FILE},
 * {@value #SQL_FILE}, {@value #FOREIGN_KEY_FILE} and {@value #REPORT_FILE}. Equal inputs produce the same
 * bytes. Partition declarations additionally write {@value #MAINTENANCE_FILE}.
 * Files are written only after every check passed.
 * </p>
 * <p>
 * When the declarations cannot be compiled or their SQL cannot be generated,
 * the run fails and the output directory holds only a {@value #REPORT_FILE}
 * with status {@code FAILED}, the stage and the errors, and, when the compiler
 * got that far, {@value #PARTIAL_CANDIDATE_FILE} for diagnosis. The candidate,
 * scope and SQL of an earlier run are removed, so that they are not mistaken
 * for the output of this run.
 * </p>
 */
@Getter
@Setter
public class GenerateJavaSchemaCommand extends AbstractCommand {
	/** The desired schema. */
	public static final String CANDIDATE_FILE = "candidate-schema.xml";
	/** The managed scope to keep for the next run. */
	public static final String SCOPE_FILE = "managed-scope.yaml";
	/** Partition initialization and ongoing maintenance, present only with policies. */
	public static final String MAINTENANCE_FILE = "maintenance.yaml";
	/** SQL from the baseline to the candidate; empty without differences. */
	public static final String SQL_FILE = "schema-changes.sql";
	/** Logical relationships, readable by VirtualForeignKeyLoader. */
	public static final String FOREIGN_KEY_FILE = "foreignkey/java-schema.txt";
	/** Fingerprints, resolved identities and notes. */
	public static final String REPORT_FILE = "java-schema-report.json";
	/**
	 * The candidate as far as a failed run got; incomplete, not a baseline. Only
	 * a failed run writes it.
	 */
	public static final String PARTIAL_CANDIDATE_FILE = "partial-candidate-schema.xml";
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.java-schema-report";
	/** Format version of the JSON report. */
	public static final int REPORT_FORMAT_VERSION = 2;

	private static final String STATUS_SUCCEEDED = "SUCCEEDED";

	private static final String STATUS_FAILED = "FAILED";

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	/** Names of the annotated classes, on the context class loader. */
	private List<String> classNames = new ArrayList<>();
	/** Output directory. */
	private File outputDirectory;
	/** Schema XML of the current database; not set for a new database. */
	private File baselineFile;
	/**
	 * {@value #REPORT_FILE} of the run whose {@value #CANDIDATE_FILE} is the
	 * baseline. It proves that the baseline is that reviewed candidate rather than
	 * an export, so that intended changes of managed SQL expressions generate SQL.
	 */
	private File baselineReportFile;
	/** {@value #SCOPE_FILE} of the previous run; not set in the first run. */
	private File managedScopeFile;
	/** Schema XML files that complete the declarations. */
	private List<File> supplementFiles = new ArrayList<>();
	/** YAML file of explicit drops; see {@link JavaSchemaFiles}. */
	private File dropsFile;
	/** YAML file of column renames, the same as for the schema diff. */
	private File renamesFile;
	/** Drops managed objects that are no longer declared. */
	private boolean completeScope;
	/**
	 * Schema of tables that name none. Without a baseline it is taken as existing,
	 * whereas the SQL creates any other schema.
	 */
	private String defaultSchema;
	/**
	 * LOWER (default) or UPPER, for new names that follow the naming convention.
	 */
	private String nameCase;
	/** Database product, needed when the baseline does not record it. */
	private String databaseProduct;
	/** Database version such as {@code 17} or {@code 8.4}. */
	private String databaseVersion;

	/** Result of the last run, or {@code null}. */
	@Setter(AccessLevel.NONE)
	private SchemaDeclarationResult result;

	@Override
	protected void doRun() {
		result = null;
		if (classNames == null || classNames.isEmpty()) {
			throw new CommandException("Set classNames to the annotated classes that declare the schema");
		}
		if (outputDirectory == null) {
			throw new CommandException("Set outputDirectory");
		}
		final Map<String, File> outputs = outputs();
		final DbCommonObject<?> baseline = baselineFile == null ? null : read(baselineFile);
		final ManagedScope previous = managedScopeFile == null ? ManagedScope.EMPTY
				: JavaSchemaFiles.readScope(managedScopeFile);
		final BaselineProvenance provenance = provenance();
		final SchemaDeclaration declaration = declaration();
		final SchemaDeclarationResult compiled;
		try {
			compiled = declaration.compile(baseline, previous, provenance);
		} catch (final SchemaDeclarationException e) {
			writeFailure(outputs, declaration, provenance, "COMPILE", e.getErrors(), e.getPartialCandidate(),
					e.getNotes());
			throw e;
		}
		final DbCommonObject<?> candidate = compiled.candidate();
		// An unknown database is a configuration error, like a missing input: nothing is written.
		final Dialect dialect = dialect(candidate);
		final Map<String, String> texts = new LinkedHashMap<>();
		final List<SqlOperation> operations;
		try {
			operations = diff(baseline == null ? empty((Catalog) candidate) : baseline, candidate);
			texts.put(CANDIDATE_FILE, xml(candidate));
			texts.put(SCOPE_FILE, JavaSchemaFiles.toYaml(compiled.managedScope()));
			texts.put(SQL_FILE, sql(operations));
			texts.put(FOREIGN_KEY_FILE, virtualForeignKeys(candidate));
			if (!compiled.partitionPolicies().isEmpty()) {
				texts.put(MAINTENANCE_FILE, JavaSchemaFiles.maintenanceYaml(compiled.partitionPolicies()));
			}
		} catch (final RuntimeException e) {
			writeFailure(outputs, declaration, provenance, "SQL", List.of(String.valueOf(e.getMessage())), candidate,
					compiled.notes());
			throw e;
		}
		texts.put(REPORT_FILE, report(declaration, compiled, dialect, operations.size(), texts, provenance));
		remove(outputs.get(PARTIAL_CANDIDATE_FILE));
		if (!texts.containsKey(MAINTENANCE_FILE)) remove(outputs.get(MAINTENANCE_FILE));
		write(outputs, texts);
		result = compiled;
		compiled.notes().forEach(note -> {
			if (note.code() == SchemaDeclarationResult.Code.VIRTUAL_FOREIGN_KEY_INDEX_CREATED) {
				warn(note.toString());
			} else {
				info(note);
			}
		});
		info(operations.size() + " SQL operations: " + outputs.get(SQL_FILE));
	}

	/** The outputs, which must not replace an input such as the kept scope. */
	private Map<String, File> outputs() {
		final Set<File> inputs = new LinkedHashSet<>();
		for (final File file : new File[] { baselineFile, baselineReportFile, managedScopeFile, dropsFile,
				renamesFile }) {
			if (file != null) {
				inputs.add(normalize(file));
			}
		}
		supplementFiles.forEach(file -> inputs.add(normalize(file)));
		final Map<String, File> outputs = new LinkedHashMap<>();
		for (final String name : List.of(CANDIDATE_FILE, SCOPE_FILE, SQL_FILE, MAINTENANCE_FILE, FOREIGN_KEY_FILE, REPORT_FILE, PARTIAL_CANDIDATE_FILE)) {
			final File file = normalize(new File(outputDirectory, name));
			if (inputs.contains(file)) {
				throw new CommandException("The output " + file + " would replace an input; use another"
						+ " outputDirectory and copy the file after the review");
			}
			outputs.put(name, file);
		}
		return outputs;
	}

	/**
	 * Verifies that {@link #baselineReportFile} describes the baseline: a report of
	 * this command, of a known format version, whose candidate is the baseline.
	 */
	private BaselineProvenance provenance() {
		if (baselineReportFile == null) {
			return BaselineProvenance.EXPORTED_OR_UNKNOWN;
		}
		if (baselineFile == null) {
			throw new CommandException("baselineReportFile needs the baselineFile whose run it reports");
		}
		final JsonNode report;
		try {
			report = MAPPER.readTree(Files.readString(baselineReportFile.toPath(), StandardCharsets.UTF_8));
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot read " + baselineReportFile, e);
		} catch (final JacksonException e) {
			throw new CommandException("baselineReportFile is not JSON: " + baselineReportFile, e);
		}
		final String type = report.path("artifactType").asString(null);
		if (!ARTIFACT_TYPE.equals(type)) {
			throw new CommandException("baselineReportFile is not a " + ARTIFACT_TYPE + ": " + baselineReportFile);
		}
		final JsonNode version = report.path("formatVersion");
		// Version 1 differs only in its declaration fingerprint; the candidate hash is the same.
		if (!version.isIntegralNumber() || version.asInt() < 1 || version.asInt() > REPORT_FORMAT_VERSION) {
			throw new CommandException("baselineReportFile has formatVersion " + version + "; 1 or "
					+ REPORT_FORMAT_VERSION + " is required: " + baselineReportFile);
		}
		// Version 1 reports have no status and were written only on success.
		final String status = report.path("status").asString(version.asInt() == 1 ? STATUS_SUCCEEDED : null);
		if (!STATUS_SUCCEEDED.equals(status)) {
			throw new CommandException("baselineReportFile reports status " + status + ", not " + STATUS_SUCCEEDED
					+ ": a failed run has no candidate to use as a baseline: " + baselineReportFile);
		}
		final String recorded = report.path("outputSha256").path(CANDIDATE_FILE).asString(null);
		final String actual = textSha256(baselineFile);
		if (recorded == null || !recorded.equals(actual)) {
			throw new CommandException("baselineFile is not the " + CANDIDATE_FILE + " of baselineReportFile: the"
					+ " report records " + recorded + ", the baseline is " + actual + ". Use the candidate and the"
					+ " report of the same reviewed run, or leave baselineReportFile unset for an exported baseline");
		}
		return BaselineProvenance.DECLARATION_CANDIDATE;
	}

	/** SHA-256 of a text file with LF line ends, as the outputs are written. */
	private static String textSha256(final File file) {
		try {
			final String text = Files.readString(file.toPath(), StandardCharsets.UTF_8).replace("\r\n", "\n");
			return FingerprintBuilder.sha256(text.getBytes(StandardCharsets.UTF_8));
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot read " + file, e);
		}
	}

	private static File normalize(final File file) {
		return file.toPath().toAbsolutePath().normalize().toFile();
	}

	private SchemaDeclaration declaration() {
		final SchemaDeclaration.Builder builder = SchemaDeclaration.builder();
		for (final String name : classNames) {
			try {
				builder.declare(Class.forName(name, false, Thread.currentThread().getContextClassLoader()));
			} catch (final ClassNotFoundException | LinkageError e) {
				throw new CommandException("Schema class " + name + " cannot be loaded: " + e
						+ "; compile it and put it on the class path", e);
			}
		}
		for (final File file : supplementFiles) {
			final DbCommonObject<?> supplement = read(file);
			if (supplement instanceof final Catalog catalog) {
				builder.supplement(catalog);
			} else if (supplement instanceof final Schema schema) {
				builder.supplement(schema);
			} else {
				((SchemaCollection) supplement).forEach(builder::supplement);
			}
		}
		if (dropsFile != null) {
			builder.drop(JavaSchemaFiles.readDrops(dropsFile).toArray(SchemaDrop[]::new));
		}
		if (renamesFile != null) {
			final RenameDeclarations renames = RenamesFile.read(renamesFile);
			if (!renames.tables().isEmpty()) {
				throw new RenameDeclarationException(
						"generateJavaSchema does not support table renames: " + renames.tables());
			}
			builder.columnRenames(renames.columns());
		}
		if (completeScope) {
			builder.completeScope();
		}
		if (defaultSchema != null) {
			builder.defaultSchema(defaultSchema);
		}
		if (nameCase != null) {
			try {
				builder.nameCase(SchemaDeclaration.NameCase.valueOf(nameCase.strip().toUpperCase(Locale.ROOT)));
			} catch (final IllegalArgumentException e) {
				throw new CommandException("nameCase must be LOWER or UPPER: " + nameCase);
			}
		}
		if (databaseProduct == null && databaseVersion != null || databaseProduct != null && databaseVersion == null) {
			throw new CommandException("Set databaseProduct and databaseVersion together");
		}
		if (databaseProduct != null) {
			if (!databaseVersion.matches("\\d+(\\.\\d+)*")) {
				throw new CommandException("databaseVersion must be a number such as 17 or 8.4: " + databaseVersion);
			}
			final String[] version = databaseVersion.split("\\.");
			builder.database(databaseProduct, Integer.parseInt(version[0]),
					version.length > 1 ? Integer.parseInt(version[1]) : 0);
		}
		return builder.build();
	}

	private static DbCommonObject<?> read(final File file) {
		final DbCommonObject<?> schema;
		try {
			schema = SchemaUtils.readXml(file);
		} catch (final IOException e) {
			throw new UncheckedIOException("Schema XML cannot be read: " + file, e);
		}
		if (schema instanceof Catalog || schema instanceof Schema || schema instanceof SchemaCollection) {
			return schema;
		}
		throw new CommandException("Schema XML must hold a catalog, schemas or a schema: " + file);
	}

	/** The database that the SQL is for; generic SQL would be a guess. */
	private static Dialect dialect(final DbCommonObject<?> candidate) {
		Dialect dialect = null;
		if (candidate instanceof final Catalog catalog && catalog.getProductName() != null) {
			dialect = catalog.getDialect();
		} else if (candidate instanceof final Schema schema) {
			dialect = schema.getProductName() == null ? null : schema.getDialect();
		} else {
			for (final Schema schema : candidate instanceof final Catalog catalog ? catalog.getSchemas()
					: (SchemaCollection) candidate) {
				if (schema.getProductName() != null) {
					dialect = schema.getDialect();
					break;
				}
			}
		}
		if (dialect == null || dialect.getClass() == Dialect.class) {
			throw new CommandException("The target database is unknown: set databaseProduct and databaseVersion, or use"
					+ " a baseline that records them, with the dialect module on the class path");
		}
		return dialect;
	}

	/** A new database, in which only the default schema exists. */
	private Catalog empty(final Catalog candidate) {
		final Catalog catalog = candidate.clone();
		catalog.getSchemas().clear();
		candidate.getSchemas().stream().filter(s -> s.getName() != null && s.getName().equals(defaultSchema))
				.forEach(s -> catalog.getSchemas().add(new Schema(s.getName())));
		return catalog;
	}

	private List<SqlOperation> diff(final DbCommonObject<?> baseline, final DbCommonObject<?> candidate) {
		final GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOut(getOut());
		command.setConsoleOutputLevel(getConsoleOutputLevel());
		command.setOriginal(physicalSchema(baseline));
		command.setTarget(physicalSchema(candidate));
		if (renamesFile != null) {
			command.setRenameDetection(RenameDetection.EXPLICIT);
			command.setRenamesFile(renamesFile);
		}
		command.run();
		return command.getSqlOperations();
	}

	/** Virtual relationships stay in the candidate, but never enter the DDL diff. */
	private static DbCommonObject<?> physicalSchema(final DbCommonObject<?> source) {
		final DbCommonObject<?> copy = source instanceof Catalog c ? c.clone()
				: source instanceof Schema s ? s.clone() : ((SchemaCollection) source).clone();
		SchemaUtils.toTables(copy).forEach(table -> table.getConstraints()
				.removeIf(c -> c instanceof ForeignKeyConstraint fk && fk.isVirtual()));
		return copy;
	}

	private static String virtualForeignKeys(final DbCommonObject<?> candidate) {
		final StringBuilder text = new StringBuilder();
		for (final var table : SchemaUtils.toTables(candidate)) {
			for (final var key : table.getConstraints().getForeignKeyConstraints()) {
				if (key.isVirtual()) {
					text.append(relationshipSide(table, key.getColumns().stream().map(c -> c.getName()).toList()))
							.append(" -> ")
							.append(relationshipSide(key.getRelatedTable(), key.getRelatedColumns().stream()
									.map(c -> c.getName()).toList())).append('\n');
				}
			}
		}
		return text.toString();
	}

	private static String relationshipSide(final Table table, final List<String> columns) {
		final List<String> names = new ArrayList<>();
		if (table.getSchemaName() != null) {
			names.add(table.getSchemaName());
		}
		names.add(table.getName());
		// The existing text format has no identifier quoting. Refuse lossy output.
		for (final String identifier : java.util.stream.Stream.concat(names.stream(), columns.stream()).toList()) {
			if (identifier == null || identifier.isBlank() || !identifier.equals(identifier.strip())
					|| identifier.matches("(?s).*[.,()\\r\\n#].*") || identifier.contains("->")) {
				throw new CommandException("Virtual FK text cannot represent identifier: " + identifier);
			}
		}
		return String.join(".", names) + "(" + String.join(",", columns) + ")";
	}

	private static String xml(final DbCommonObject<?> object) {
		final StringWriter writer = new StringWriter();
		try {
			object.writeXml(writer);
		} catch (final XMLStreamException e) {
			throw new CommandException("The candidate schema cannot be written as XML", e);
		}
		return lines(writer);
	}

	private static String sql(final List<SqlOperation> operations) {
		final StringWriter writer = new StringWriter();
		try {
			new WriterSqlExecutor(writer).execute(operations);
		} catch (final Exception e) {
			throw new CommandException("The SQL cannot be written", e);
		}
		return lines(writer);
	}

	/** The same line ends on every platform. */
	private static String lines(final StringWriter writer) {
		return writer.toString().replace("\r\n", "\n");
	}

	private String report(final SchemaDeclaration declaration, final SchemaDeclarationResult compiled,
			final Dialect dialect, final int operations, final Map<String, String> texts,
			final BaselineProvenance provenance) {
		final Map<String, Object> report = new LinkedHashMap<>();
		report.put("artifactType", ARTIFACT_TYPE);
		report.put("formatVersion", REPORT_FORMAT_VERSION);
		report.put("status", STATUS_SUCCEEDED);
		report.put("database", database(dialect));
		putInputs(report, declaration, provenance);
		final Map<String, String> hashes = new LinkedHashMap<>();
		texts.forEach((name, text) -> hashes.put(name, textSha256(text)));
		report.put("outputSha256", hashes);
		report.put("sqlOperations", operations);
		report.put("tables", compiled.tables().stream().map(table -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			map.put("class", table.type().getName());
			map.put("catalog", table.catalog());
			map.put("schema", table.schema());
			map.put("name", table.name());
			map.put("columns", table.columns());
			return map;
		}).toList());
		report.put("notes", notes(compiled.notes()));
		return json(report);
	}

	private static Map<String, Object> database(final Dialect dialect) {
		if (dialect == null) {
			return null;
		}
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", dialect.getProductName());
		database.put("dialect", dialect.getClass().getName());
		return database;
	}

	private static List<Map<String, Object>> notes(final List<SchemaDeclarationResult.Note> notes) {
		return notes.stream().map(note -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			map.put("code", note.code().name());
			map.put("object", note.object());
			map.put("message", note.message());
			return map;
		}).toList();
	}

	private static String json(final Map<String, Object> report) {
		return MAPPER.writeValueAsString(report).replace("\r\n", "\n") + "\n";
	}

	private static String textSha256(final String text) {
		return FingerprintBuilder.sha256(text.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Replaces the outputs of an earlier run with a report that says that this
	 * run failed and published no plan, and with the partial candidate if any.
	 */
	private void writeFailure(final Map<String, File> outputs, final SchemaDeclaration declaration,
			final BaselineProvenance provenance, final String stage, final List<String> errors,
			final DbCommonObject<?> partialCandidate, final List<SchemaDeclarationResult.Note> notes) {
		final Map<String, String> texts = new LinkedHashMap<>();
		if (partialCandidate != null) {
			try {
				texts.put(PARTIAL_CANDIDATE_FILE, xml(partialCandidate));
			} catch (final RuntimeException e) {
				// The report is more important than a partial candidate that cannot be written.
			}
		}
		final Map<String, Object> report = new LinkedHashMap<>();
		report.put("artifactType", ARTIFACT_TYPE);
		report.put("formatVersion", REPORT_FORMAT_VERSION);
		report.put("status", STATUS_FAILED);
		report.put("executablePlan", false);
		Dialect dialect = null;
		if (partialCandidate != null) {
			try {
				dialect = dialect(partialCandidate);
			} catch (final RuntimeException e) {
				// The target database is not known yet.
			}
		}
		report.put("database", database(dialect));
		putInputs(report, declaration, provenance);
		final Map<String, Object> failure = new LinkedHashMap<>();
		failure.put("stage", stage);
		failure.put("errors", errors);
		report.put("failure", failure);
		final Map<String, String> hashes = new LinkedHashMap<>();
		texts.forEach((name, text) -> hashes.put(name, textSha256(text)));
		report.put("outputSha256", hashes);
		report.put("notes", notes(notes));
		texts.put(REPORT_FILE, json(report));
		for (final String name : List.of(CANDIDATE_FILE, SCOPE_FILE, SQL_FILE, MAINTENANCE_FILE, FOREIGN_KEY_FILE, PARTIAL_CANDIDATE_FILE)) {
			remove(outputs.get(name));
		}
		write(outputs, texts);
	}

	private static void remove(final File file) {
		try {
			Files.deleteIfExists(file.toPath());
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot remove the earlier output " + file, e);
		}
	}

	private void putInputs(final Map<String, Object> report, final SchemaDeclaration declaration,
			final BaselineProvenance provenance) {
		report.put("scope", completeScope ? "COMPLETE" : "PARTIAL");
		report.put("baselineProvenance", baselineFile == null ? "NONE" : provenance.name());
		final Map<String, Object> inputs = new LinkedHashMap<>();
		inputs.put("structuralFingerprint", declaration.structuralFingerprint());
		inputs.put("fingerprintVersion", SchemaDeclaration.FINGERPRINT_VERSION);
		inputs.put("baselineSha256", sha256(baselineFile));
		inputs.put("baselineReportSha256", sha256(baselineReportFile));
		inputs.put("managedScopeSha256", sha256(managedScopeFile));
		inputs.put("supplementSha256", supplementFiles.stream().map(GenerateJavaSchemaCommand::sha256).toList());
		inputs.put("dropsSha256", sha256(dropsFile));
		inputs.put("renamesSha256", sha256(renamesFile));
		report.put("inputs", inputs);
	}

	private static String sha256(final File file) {
		if (file == null) {
			return null;
		}
		try {
			return FingerprintBuilder.sha256(Files.readAllBytes(file.toPath()));
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot read " + file, e);
		}
	}

	private void write(final Map<String, File> outputs, final Map<String, String> texts) {
		try {
			Files.createDirectories(outputDirectory.toPath());
			for (final Map.Entry<String, String> text : texts.entrySet()) {
				Files.createDirectories(outputs.get(text.getKey()).toPath().getParent());
				Files.writeString(outputs.get(text.getKey()).toPath(), text.getValue(), StandardCharsets.UTF_8);
			}
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot write to " + outputDirectory, e);
		}
	}
}
