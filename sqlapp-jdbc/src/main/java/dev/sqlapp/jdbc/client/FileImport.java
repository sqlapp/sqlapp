/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Loads a CSV, TSV, XLSX, JSONL, YAML or Parquet file into the table of a
 * registered type.
 *
 * <pre>{@code
 * ImportResult result = jdbc.importFile(Path.of("products.csv")).into(Product.class).merge();
 * }</pre>
 * <p>
 * Text tables use a header; object records and Parquet provide field names.
 * Names match columns or properties ignoring case. The whole file is validated
 * first; with any error nothing is written and an
 * {@link ImportValidationException} lists the errors with their lines. A
 * failure while loading undoes all changes of the target.
 * </p>
 * <p>
 * A column that is not in the file keeps its value in an updated row and gets
 * the database default in a new one. Values are used as they are in the file;
 * every change, such as {@link #rtrim}, is requested explicitly. Columns are
 * named by column or property name. Configuration names that resolve to
 * different columns as a column name and a property name are rejected as
 * ambiguous, ignoring case. The normalization order is fixed: trim, replace,
 * NULL, type conversion, validation, duplicate check.
 * </p>
 * <p>
 * An instance is not thread-safe.
 * </p>
 */
public final class FileImport extends InputSettings {

	/** Default for {@link #maxErrors}. */
	public static final int DEFAULT_MAX_ERRORS = 100;

	/** Default for {@link #stagingCommitRows}. */
	public static final int DEFAULT_STAGING_COMMIT_ROWS = 10_000;

	/** A resolved input file with its display label for errors and reports. */
	record ResolvedFile(Path path, String label) {
	}

	private final SqlappJdbcClient client;
	private final List<Path> paths;
	private final boolean singleFile;
	private final Path directory;
	private boolean recursive;
	private String glob;
	private final Map<String, ColumnRule> rules = new LinkedHashMap<>();
	private final Map<String, String> headers = new LinkedHashMap<>();
	private final Set<String> ignored = new LinkedHashSet<>();
	private final List<String> matchKey = new ArrayList<>();
	private final List<String> updateColumns = new ArrayList<>();
	private Charset charset = StandardCharsets.UTF_8;
	private boolean charsetConfigured;
	private ImportFormat format;
	private String sheetName;
	private int sheetIndex;
	private int headerRow = 1;
	private boolean rejectFormulas;
	private boolean excelOptions;
	private Class<?> type;
	private boolean keepIdentity;
	private int maxErrors = DEFAULT_MAX_ERRORS;
	private StagingMode staging = StagingMode.AUTO;
	private String stagingTable;
	private Integer stagingCommitRows;
	private ImportValueValidator valueValidator;
	private final Set<String> binaryFileColumns = new LinkedHashSet<>();
	private Path fileDirectory;
	private boolean expressions;
	private boolean allowOutsideFileDirectory;
	private int maxFileBytes = 16 * 1024 * 1024;
	private boolean maxFileBytesConfigured;
	private final Map<String, Object> expressionVariables = new LinkedHashMap<>();

	/**
	 * Reads path-valued fields as binary files beneath the given directory.
	 * Names resolve as DB columns or mapped properties. NULL stays NULL; an empty
	 * path is invalid. Files are materialized, with a default limit of 16 MiB each.
	 */
	public FileImport binaryFiles(final Path directory, final String... columns) {
		this.fileDirectory = Objects.requireNonNull(directory, "directory");
		binaryFileColumns.addAll(names(columns));
		return this;
	}

	/**
	 * Enables whole-cell ${...} MVEL expressions for trusted input only. Expressions
	 * can execute arbitrary Java and run during both validation and loading; they
	 * must be repeatable and free of side effects. File results and file helpers
	 * use the given directory. This is not a sandbox.
	 */
	public FileImport expressions(final Path directory) {
		this.fileDirectory = Objects.requireNonNull(directory, "directory");
		this.expressions = true;
		return this;
	}

	/** Variables for explicitly enabled MVEL expressions. */
	public FileImport expressionVariables(final Map<String, ?> variables) {
		Objects.requireNonNull(variables, "variables").forEach((name, value) ->
				expressionVariables.put(requireName(name, "variable"), value));
		return this;
	}

	/** Allows binaryFiles to follow absolute paths and links outside its directory. */
	public FileImport allowOutsideFileDirectory() {
		this.allowOutsideFileDirectory = true;
		return this;
	}

	/**
	 * Maximum materialized bytes per file or binary expression result. MVEL helpers
	 * allocate before this check; this limit does not constrain arbitrary Java code.
	 */
	public FileImport maxFileBytes(final int bytes) {
		if (bytes <= 0 || bytes == Integer.MAX_VALUE)
			throw new IllegalArgumentException("maxFileBytes must be between 1 and Integer.MAX_VALUE - 1");
		this.maxFileBytes = bytes;
		this.maxFileBytesConfigured = true;
		return this;
	}

	ImportReader evaluate(final ImportReader reader, final EntityBinding binding,
			final ImportOperation operation, final boolean objectRecords) {
		if (binaryFileColumns.isEmpty() && !expressions)
			return reader;
		try {
			return new EvaluatingImportReader(reader, this, binding, operation, objectRecords,
					binaryFileColumns, fileDirectory, expressions, expressionVariables, maxFileBytes,
					allowOutsideFileDirectory);
		} catch (final RuntimeException e) {
			try {
				reader.close();
			} catch (final java.io.IOException closing) {
				e.addSuppressed(closing);
			}
			throw e;
		}
	}

	void validateFileValues(final EntityBinding binding, final ImportOperation operation) {
		if (!expressions && !expressionVariables.isEmpty())
			throw new IllegalArgumentException("expressionVariables requires expressions(directory)");
		if (allowOutsideFileDirectory && binaryFileColumns.isEmpty())
			throw new IllegalArgumentException("allowOutsideFileDirectory requires binaryFiles(directory, columns)");
		if (maxFileBytesConfigured && !expressions && binaryFileColumns.isEmpty())
			throw new IllegalArgumentException("maxFileBytes requires binaryFiles or expressions");
		if (binaryFileColumns.isEmpty())
			return;
		final ImportColumns columns = new ImportColumns(binding, this, operation);
		for (final String name : binaryFileColumns) {
			final var column = columns.requireColumn(name);
			if (column.getDataType() == null || !column.getDataType().isBinary() || column.getArrayDimension() > 0)
				throw new IllegalArgumentException("binaryFiles needs a scalar binary column: " + name);
		}
	}

	FileImport(final SqlappJdbcClient client, final Path path) {
		this.client = client;
		this.paths = List.of(Objects.requireNonNull(path, "path"));
		this.singleFile = true;
		this.directory = null;
	}

	private FileImport(final SqlappJdbcClient client, final List<Path> paths, final Path directory) {
		this.client = client;
		this.paths = paths;
		this.singleFile = false;
		this.directory = directory;
	}

	static FileImport ofFiles(final SqlappJdbcClient client, final Collection<Path> paths) {
		Objects.requireNonNull(paths, "paths");
		final List<Path> copy = new ArrayList<>(paths.size());
		for (final Path p : paths) {
			copy.add(Objects.requireNonNull(p, "path"));
		}
		if (copy.isEmpty()) {
			throw new IllegalArgumentException("Name at least one file");
		}
		return new FileImport(client, List.copyOf(copy), null);
	}

	static FileImport ofDirectory(final SqlappJdbcClient client, final Path directory) {
		return new FileImport(client, List.of(), Objects.requireNonNull(directory, "directory"));
	}

	/**
	 * Includes files in subdirectories when importing from a directory. By default
	 * only direct children of the directory are read.
	 */
	public FileImport recursive() {
		return recursive(true);
	}

	/**
	 * Whether to include files in subdirectories when importing from a directory.
	 */
	public FileImport recursive(final boolean recursive) {
		if (directory == null) {
			throw new IllegalArgumentException("recursive applies only to importDirectory(...)");
		}
		this.recursive = recursive;
		return this;
	}

	/**
	 * Filters files in a directory with a glob pattern such as {@code "*.csv"} or
	 * {@code "2026/*.csv"}. Patterns without {@code /} match file names; patterns
	 * containing {@code /} match paths relative to the directory using {@code /}.
	 */
	public FileImport glob(final String pattern) {
		if (directory == null) {
			throw new IllegalArgumentException("glob applies only to importDirectory(...)");
		}
		requireName(pattern, "pattern");
		FileSystems.getDefault().getPathMatcher("glob:" + pattern);
		this.glob = pattern;
		return this;
	}

	/** The registered type whose table receives the records. */
	public FileImport into(final Class<?> type) {
		this.type = Objects.requireNonNull(type, "type");
		return this;
	}

	/** Charset of the file; UTF-8 by default. */
	public FileImport charset(final Charset charset) {
		this.charset = Objects.requireNonNull(charset, "charset");
		this.charsetConfigured = true;
		return this;
	}

	/** Charset of the file by name, such as {@code windows-31j}. */
	public FileImport charset(final String charset) {
		return charset(Charset.forName(charset));
	}

	/**
	 * Format of the file; inferred from its extension by default. Both {@code yaml}
	 * and {@code yml} select {@link ImportFormat#YAML}.
	 */
	public FileImport format(final ImportFormat format) {
		this.format = Objects.requireNonNull(format, "format");
		return this;
	}

	// ---- columns ---------------------------------------------------------------

	/** Selects an XLSX sheet by exact name. By default the first sheet is used. */
	public FileImport sheet(final String name) {
		sheetName = requireName(name, "sheet");
		excelOptions = true;
		return this;
	}

	/**
	 * Selects an XLSX sheet by zero-based workbook position, including hidden
	 * sheets.
	 */
	public FileImport sheet(final int index) {
		if (index < 0)
			throw new IllegalArgumentException("sheet index must be non-negative");
		sheetIndex = index;
		sheetName = null;
		excelOptions = true;
		return this;
	}

	/** Selects the one-based XLSX header row; preceding rows are skipped. */
	public FileImport headerRow(final int row) {
		if (row < 1 || row > 1_048_576)
			throw new IllegalArgumentException("headerRow must be 1..1048576");
		headerRow = row;
		excelOptions = true;
		return this;
	}

	/**
	 * Refuses formula cells instead of using their saved results. No formulas are
	 * executed.
	 */
	public FileImport rejectFormulas() {
		rejectFormulas = true;
		excelOptions = true;
		return this;
	}

	String sheetName() {
		return sheetName;
	}

	int sheetIndex() {
		return sheetIndex;
	}

	int headerRow() {
		return headerRow;
	}

	boolean isRejectFormulas() {
		return rejectFormulas;
	}

	boolean hasExcelOptions() {
		return excelOptions;
	}

	/** Uses a header name of the file for a column. */
	public FileImport mapColumn(final String header, final String column) {
		headers.put(key(header, "header"), requireName(column, "column"));
		return this;
	}

	/** Header names that are not imported. */
	public FileImport ignoreColumns(final String... headers) {
		for (final String header : headers) {
			ignored.add(key(header, "header"));
		}
		return this;
	}

	/**
	 * Columns by which {@link #update()} and {@link #merge()} match rows; the
	 * primary key by default. They must be another unique key of the table.
	 * Primary-key columns in the file are then used for new rows only.
	 */
	public FileImport matchKey(final String... columns) {
		matchKey.clear();
		matchKey.addAll(names(columns));
		return this;
	}

	/**
	 * Columns that are changed in existing rows; all columns of the file except
	 * keys by default. Other columns are then used for new rows only.
	 */
	public FileImport updateColumns(final String... columns) {
		updateColumns.clear();
		updateColumns.addAll(names(columns));
		return this;
	}

	/** Writes identity values from the file instead of refusing the column. */
	public FileImport keepIdentity() {
		this.keepIdentity = true;
		return this;
	}

	// ---- normalization
	// -----------------------------------------------------------

	/** Removes trailing spaces (U+0020), or those of {@link #trimCharacters}. */
	public FileImport rtrim(final String... columns) {
		return trim(new Trim(false, true), columns);
	}

	/** Removes leading spaces (U+0020), or those of {@link #trimCharacters}. */
	public FileImport ltrim(final String... columns) {
		return trim(new Trim(true, false), columns);
	}

	/**
	 * Removes leading and trailing spaces, like {@link #ltrim} and {@link #rtrim}.
	 */
	public FileImport trim(final String... columns) {
		return trim(new Trim(true, true), columns);
	}

	private FileImport trim(final Trim trim, final String... columns) {
		for (final String column : names(columns)) {
			final ColumnRule rule = rule(column);
			rule.trim = rule.trim == null ? trim
					: new Trim(rule.trim.left() || trim.left(), rule.trim.right() || trim.right());
		}
		return this;
	}

	/**
	 * The characters that trimming removes from this column instead of U+0020, for
	 * example {@code " \u3000"} to add the ideographic space.
	 */
	public FileImport trimCharacters(final String column, final String characters) {
		if (Objects.requireNonNull(characters, "characters").isEmpty()) {
			throw new IllegalArgumentException("characters must not be empty");
		}
		rule(column).trimCharacters = characters;
		return this;
	}

	/** Turns an empty string into NULL. */
	public FileImport emptyToNull(final String... columns) {
		names(columns).forEach(column -> rule(column).emptyToNull = true);
		return this;
	}

	/** Turns an empty string and one of spaces (U+0020) only into NULL. */
	public FileImport blankToNull(final String... columns) {
		names(columns).forEach(column -> rule(column).blankToNull = true);
		return this;
	}

	/** Turns these texts into NULL. */
	public FileImport nullIf(final String column, final String... values) {
		rule(column).nullValues.addAll(List.of(values));
		return this;
	}

	/** Replaces whole values, for example a code of another system. */
	public FileImport replaceValues(final String column, final Map<String, String> replacements) {
		rule(column).replacements.putAll(replacements);
		return this;
	}

	/**
	 * Pattern of a date or time column, as in
	 * {@link java.time.format.DateTimeFormatter}. Without it ISO 8601 is expected,
	 * with {@code T} or a space between date and time.
	 */
	public FileImport dateFormat(final String column, final String pattern) {
		java.time.format.DateTimeFormatter.ofPattern(pattern);
		rule(column).dateFormat = pattern;
		return this;
	}

	/** Pattern of a numeric column, as in {@link java.text.DecimalFormat}. */
	public FileImport numberFormat(final String column, final String pattern) {
		ImportValues.numberFormat(pattern);
		rule(column).numberFormat = pattern;
		return this;
	}

	// ---- execution settings
	// --------------------------------------------------------

	/**
	 * Optional per-value validator run during the pre-write validation pass after
	 * Schema validation succeeds for a cell, for example
	 * {@link BeanValidation#defaults(Class[])}. Never runs during the write pass.
	 */
	public FileImport valueValidator(final ImportValueValidator validator) {
		this.valueValidator = Objects.requireNonNull(validator, "validator");
		return this;
	}

	/** Number of errors after which validation stops. */
	public FileImport maxErrors(final int maxErrors) {
		if (maxErrors <= 0) {
			throw new IllegalArgumentException("maxErrors must be greater than zero");
		}
		this.maxErrors = maxErrors;
		return this;
	}

	/** Whether {@link #update()} and {@link #merge()} use a staging table. */
	public FileImport staging(final StagingMode staging) {
		this.staging = Objects.requireNonNull(staging, "staging");
		return this;
	}

	/**
	 * Uses an existing, empty staging table, so that no DDL runs. It implies
	 * {@link StagingMode#REQUIRED}. The name is used as written, optionally as
	 * {@code schema.table}; the rows are deleted at the end.
	 */
	public FileImport stagingTable(final String name) {
		this.stagingTable = requireName(name, "name");
		return this;
	}

	/**
	 * Rows after which loading the staging table with JDBC batches is committed. It
	 * has no effect on the direct load of a database. The target is always changed
	 * in one transaction. Refused inside a transaction and without a staging table.
	 */
	public FileImport stagingCommitRows(final int rows) {
		if (rows <= 0) {
			throw new IllegalArgumentException("rows must be greater than zero");
		}
		this.stagingCommitRows = rows;
		return this;
	}

	// ---- operations
	// ------------------------------------------------------------------

	/**
	 * Checks the file as the operation would, without writing.
	 *
	 * @throws ImportException when the operation cannot run on this database with
	 *                         these settings
	 */
	public ImportReport validate(final ImportOperation operation) {
		return new ImportRunner(client, this, Objects.requireNonNull(operation, "operation")).validate();
	}

	/** Adds every record. */
	public ImportResult insert() {
		return new ImportRunner(client, this, ImportOperation.INSERT).run();
	}

	/** Updates the rows that match a record. */
	public ImportResult update() {
		return new ImportRunner(client, this, ImportOperation.UPDATE).run();
	}

	/** Updates the rows that match a record and adds the other records. */
	public ImportResult merge() {
		return new ImportRunner(client, this, ImportOperation.MERGE).run();
	}

	/**
	 * Validates and loads the file into a staging table, then invokes {@code work}
	 * with a {@link StagedImport} handle for SQL processing, difference preview
	 * and optional application to the target table. The staging table is always
	 * cleaned up when {@code work} returns or throws.
	 *
	 * @throws ImportException when staging is unsupported for this database,
	 *                         operation or settings
	 */
	public <R> R withStaged(final ImportOperation operation,
			final Function<? super StagedImport, ? extends R> work) {
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(work, "work");
		return new ImportRunner(client, this, operation, true).runStaged(work);
	}

	/**
	 * Validates and loads the file into a staging table, computes a SQL difference
	 * preview against the target table, and cleans up the staging table without
	 * changing the target.
	 */
	public StagedImportDiff previewDiff(final ImportOperation operation) {
		return withStaged(operation, StagedImport::previewDiff);
	}

	// ---- state
	// -------------------------------------------------------------------------

	private ColumnRule rule(final String column) {
		return rules.computeIfAbsent(requireName(column, "column"), c -> new ColumnRule());
	}

	private static List<String> names(final String... names) {
		final List<String> list = List.of(names);
		if (list.isEmpty()) {
			throw new IllegalArgumentException("Name at least one column");
		}
		list.forEach(name -> requireName(name, "column"));
		return list;
	}

	private static String requireName(final String name, final String label) {
		if (Objects.requireNonNull(name, label).isBlank()) {
			throw new IllegalArgumentException(label + " must not be blank");
		}
		return name;
	}

	/** Header names are compared without outer spaces and ignoring case. */
	static String key(final String header, final String label) {
		return requireName(header, label).strip().toLowerCase(Locale.ROOT);
	}

	List<ResolvedFile> resolveFiles() {
		if (directory != null) {
			return resolveDirectory();
		}
		if (singleFile) {
			final Path p = paths.get(0);
			if (Files.isDirectory(p)) {
				throw new ImportException("Path is a directory; use importDirectory(...) instead: " + p,
						ImportException.Reason.FILE, null, null);
			}
			return List.of(new ResolvedFile(p, String.valueOf(p.getFileName())));
		}
		final Set<String> seenNames = new HashSet<>();
		boolean duplicateNames = false;
		for (final Path p : paths) {
			if (Files.isDirectory(p)) {
				throw new ImportException("Path is a directory; use importDirectory(...) instead: " + p,
						ImportException.Reason.FILE, null, null);
			}
			if (!seenNames.add(String.valueOf(p.getFileName()))) {
				duplicateNames = true;
			}
		}
		final boolean useFullPath = duplicateNames;
		return paths.stream()
				.map(p -> new ResolvedFile(p, useFullPath ? p.toString() : String.valueOf(p.getFileName()))).toList();
	}

	private List<ResolvedFile> resolveDirectory() {
		if (!Files.exists(directory)) {
			throw new ImportException("Cannot read " + directory + ": directory does not exist",
					ImportException.Reason.FILE, null, null);
		}
		if (!Files.isDirectory(directory)) {
			throw new ImportException("Not a directory; use importFile(...) instead: " + directory,
					ImportException.Reason.FILE, null, null);
		}
		final PathMatcher matcher = glob == null ? null : directory.getFileSystem().getPathMatcher("glob:" + glob);
		final boolean matchRelative = glob != null && glob.indexOf('/') >= 0;
		final List<ResolvedFile> resolved;
		try (Stream<Path> stream = Files.walk(directory, recursive ? Integer.MAX_VALUE : 1)) {
			resolved = stream.filter(Files::isRegularFile).filter(p -> {
				if (matcher == null) {
					return true;
				}
				final Path target = matchRelative ? directory.relativize(p) : p.getFileName();
				return matcher.matches(target);
			}).map(p -> new ResolvedFile(p, relativeLabel(directory, p)))
					.sorted(Comparator.comparing(ResolvedFile::label)).toList();
		} catch (final IOException e) {
			throw new ImportException("Cannot read " + directory + ": " + e, ImportException.Reason.FILE, null, e);
		}
		if (resolved.isEmpty()) {
			throw new ImportException("No files found in " + directory + (glob == null ? "" : " matching " + glob),
					ImportException.Reason.FILE, null, null);
		}
		return resolved;
	}

	private static String relativeLabel(final Path root, final Path file) {
		final Path rel = root.relativize(file);
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < rel.getNameCount(); i++) {
			if (i > 0) {
				sb.append('/');
			}
			sb.append(rel.getName(i));
		}
		return sb.toString();
	}

	String reportName(final List<ResolvedFile> resolved) {
		if (resolved.size() == 1) {
			return resolved.get(0).label();
		}
		if (directory != null) {
			return directory.getFileName() + " (" + resolved.size() + " files)";
		}
		return resolved.size() + " files";
	}

	Charset charset() {
		return charset;
	}

	boolean isCharsetConfigured() {
		return charsetConfigured;
	}

	ImportFormat format(final List<ResolvedFile> resolved) {
		if (format != null) {
			return format;
		}
		final boolean multiple = resolved.size() > 1 || directory != null;
		ImportFormat inferred = null;
		for (final ResolvedFile file : resolved) {
			final ImportFormat candidate = inferFormat(file.path(), multiple);
			if (inferred == null) {
				inferred = candidate;
			} else if (inferred != candidate) {
				throw new IllegalArgumentException("All files in one import must have the same format; found "
						+ inferred + " and " + candidate + "; use format(...) or glob(...)");
			}
		}
		return inferred;
	}

	private static ImportFormat inferFormat(final Path path, final boolean multiple) {
		final String name = String.valueOf(path.getFileName()).toLowerCase(Locale.ROOT);
		if (name.endsWith(".yml"))
			return ImportFormat.YAML;
		for (final ImportFormat candidate : ImportFormat.values()) {
			if (name.endsWith("." + candidate.name().toLowerCase(Locale.ROOT))) {
				return candidate;
			}
		}
		throw new IllegalArgumentException("Cannot tell the format from the name of " + path + "; use format(...)"
				+ (multiple ? " or glob(...)" : ""));
	}

	Class<?> type() {
		if (type == null) {
			throw new IllegalStateException("Name the target type with into(...)");
		}
		return type;
	}

	Map<String, ColumnRule> rules() {
		return rules;
	}

	Map<String, String> headers() {
		return headers;
	}

	Set<String> ignored() {
		return ignored;
	}

	List<String> matchKey() {
		return matchKey;
	}

	List<String> updateColumns() {
		return updateColumns;
	}

	boolean isKeepIdentity() {
		return keepIdentity;
	}

	int maxErrors() {
		return maxErrors;
	}

	StagingMode staging() {
		return staging;
	}

	String stagingTable() {
		return stagingTable;
	}

	Integer stagingCommitRows() {
		return stagingCommitRows;
	}

	ImportValueValidator valueValidator() {
		return valueValidator;
	}
}
