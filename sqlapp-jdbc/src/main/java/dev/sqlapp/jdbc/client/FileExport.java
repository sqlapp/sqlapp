/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.file.CsvWriter;

/**
 * Execution-local CSV_V1 export builder. Output must not be consumed before
 * success.
 */
public final class FileExport {
	interface OutputFiles {
		OutputStream create(Path path) throws IOException;

		void delete(Path path) throws IOException;
	}

	private static final OutputFiles FILES = new OutputFiles() {
		public OutputStream create(final Path path) throws IOException {
			return Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
		}

		public void delete(final Path path) throws IOException {
			Files.delete(path);
		}
	};

	private final SqlappJdbcClient client;
	private final EntityBinding binding;
	private final OutputFiles files;
	private List<String> requested;
	private boolean includeIdentity;
	private Charset charset = StandardCharsets.UTF_8;

	FileExport(final SqlappJdbcClient client, final EntityBinding binding) {
		this(client, binding, FILES);
	}

	FileExport(final SqlappJdbcClient client, final EntityBinding binding, final OutputFiles files) {
		this.client = client;
		this.binding = binding;
		this.files = files;
	}

	/**
	 * Select mapped columns/property names, preserving this order. A name that
	 * identifies different columns as a column name and a property name is refused.
	 */
	public FileExport columns(final String... names) {
		requested = List.of(names);
		return this;
	}

	/**
	 * Include mapped identity columns; re-import requires
	 * FileImport.keepIdentity().
	 */
	public FileExport includeIdentity() {
		includeIdentity = true;
		return this;
	}

	/** Advanced charset override. Both sides must use it; only UTF-8 is CSV_V1. */
	public FileExport charset(final Charset value) {
		charset = Objects.requireNonNull(value, "charset");
		return this;
	}

	private String omission(final Column column) {
		final var property = binding.propertyForColumn(column.getName());
		if (property == null)
			return "UNMAPPED";
		if (column.isHidden() || !property.writable())
			return "COMPUTED_OR_HIDDEN";
		if (column.isIdentity())
			return includeIdentity ? null : "IDENTITY";
		return property.generated() ? "GENERATED" : null;
	}

	private Column resolve(final String name) {
		final Column column = binding.inputColumn(name, "CSV export");
		if (column == null)
			throw new IllegalArgumentException("Unknown export column: " + name);
		return column;
	}

	private List<Column> selection() {
		final List<Column> columns = requested == null
				? binding.table().getColumns().stream().filter(c -> omission(c) == null).toList()
				: requested.stream().map(this::resolve).toList();
		if (columns.isEmpty() || columns.size() > 4096) {
			throw new IllegalArgumentException("CSV export requires between 1 and 4096 columns");
		}
		final Set<String> names = new HashSet<>();
		for (final Column column : columns) {
			if (column.getName().isBlank() || !column.getName().equals(column.getName().strip())) {
				throw new IllegalArgumentException("CSV header cannot round-trip through Import: " + column.getName());
			}
			if (omission(column) != null)
				throw new IllegalArgumentException("Ineligible export column: " + column.getName());
			if (!names.add(column.getName().toLowerCase(Locale.ROOT))) {
				throw new IllegalArgumentException("Duplicate or ambiguous CSV header: " + column.getName());
			}
			// Check the complete table, not just the selected columns, as Import does.
			if (binding.table().getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(column.getName()))
					.count() != 1) {
				throw new IllegalArgumentException("Ambiguous CSV header: " + column.getName());
			}
			ExportValues.requireSupported(column);
			ExportValues.checkField(column.getName());
		}
		return columns;
	}

	/**
	 * Creates a new .csv file, streaming one SELECT. Existing files are never
	 * replaced.
	 */
	public ExportResult to(final Path path) {
		Objects.requireNonNull(path, "path");
		final Path fileName = path.getFileName();
		if (fileName == null || !fileName.toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
			throw new IllegalArgumentException("CSV_V1 requires a .csv destination");
		}
		final List<Column> columns = selection();
		final List<String> names = columns.stream().map(Column::getName).toList();
		final Table table = binding.table();
		final Table projection = new Table(table.getName()).setSchemaName(table.getSchemaName())
				.setCatalogName(table.getCatalogName());
		columns.forEach(c -> projection.getColumns().add(c.clone()));
		final var registry = client.dialect().createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		registry.getTableOptions().setSelectAllColumnAsAsterisk(false);
		final var statements = registry.createSql(projection, SqlType.SELECT_TABLE);
		if (statements.size() != 1)
			throw new MappingException("Export requires exactly one SELECT");
		final List<List<String>> keys = keys(names);
		final List<ExportResult.Eligibility> eligibility = eligibility(path, names, keys);
		final StreamingProfile[] profile = new StreamingProfile[1];
		final List<ExportValues> codecs = columns.stream().map(ExportValues::new).toList();
		final var query = new SqlStatement(client, SqlSource.literal(statements.get(0).getSqlText()))
				.query((rs, row) -> {
					final String[] values = new String[columns.size()];
					for (int i = 0; i < values.length; i++) {
						values[i] = codecs.get(i).read(rs, i + 1, (long) row + 1);
					}
					return values;
				});
		boolean created = false;
		long rows = 0;
		try {
			final OutputStream output = files.create(path);
			created = true;
			try (output;
					var text = new OutputStreamWriter(output,
							charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
									.onUnmappableCharacter(CodingErrorAction.REPORT));
					var csv = new CsvWriter(text, settings -> {
						settings.setMaxCharsPerColumn(DelimitedReader.MAX_FIELD_LENGTH);
						settings.setMaxColumns(4096);
						settings.setQuoteAllFields(true);
						settings.setQuoteNulls(false);
						settings.setNullValue("");
						settings.setEmptyValue("");
						settings.setNormalizeLineEndingsWithinQuotes(false);
						settings.setIgnoreLeadingWhitespaces(false);
						settings.setIgnoreTrailingWhitespaces(false);
						settings.setSkipEmptyLines(false);
						settings.setErrorContentLength(0);
						settings.getFormat().setLineSeparator("\n");
					});
					var stream = query.stream(value -> profile[0] = value)) {
				csv.writeHeader(names.toArray(String[]::new));
				final var iterator = stream.iterator();
				while (iterator.hasNext()) {
					csv.writeRow(iterator.next());
					rows++;
				}
			}
		} catch (final Exception failure) {
			Path partial = null;
			if (created) {
				try {
					files.delete(path);
				} catch (final Exception cleanup) {
					failure.addSuppressed(cleanup);
					partial = path;
				}
			}
			throw new ExportException(failure, partial);
		}
		final var omissions = table.getColumns().stream().filter(c -> !names.contains(c.getName())).map(
				c -> new ExportResult.OmittedColumn(c.getName(), omission(c) == null ? "NOT_SELECTED" : omission(c)))
				.toList();
		return new ExportResult(path, table.getCatalogName(), table.getSchemaName(), table.getName(), names, omissions,
				rows, charset.equals(StandardCharsets.UTF_8) ? "CSV_V1" : "CSV_CUSTOM_CHARSET", charset,
				includeIdentity, keys, eligibility, profile[0], java.time.ZoneId.systemDefault().getId(),
				List.of("Selected typed values only; no live Schema or target data checks.",
						"No ordering or snapshot guarantee; omitted values and sequence state are not preserved.",
						"Database empty-string, padding, offset and precision normalization may prevent a database round trip.",
						"Driver buffering is described by streamingProfile; vendor round trips are not certified."));
	}

	private List<List<String>> keys(final List<String> names) {
		final List<List<String>> keys = new ArrayList<>();
		for (final var constraint : binding.table().getConstraints()) {
			if (constraint instanceof UniqueConstraint key)
				addKey(keys, names, key.getColumns());
		}
		for (final var index : binding.table().getIndexes()) {
			if (index.isUnique() && index.getWhere() == null)
				addKey(keys, names, index.getColumns());
		}
		return List.copyOf(keys);
	}

	private static void addKey(final List<List<String>> keys, final List<String> names,
			final dev.sqlapp.data.schemas.ReferenceColumnCollection columns) {
		if (columns.isEmpty() || columns.stream()
				.anyMatch(c -> c.getExpression() != null || c.getLength() != null || c.isIncludedColumn()))
			return;
		final var key = columns.stream().map(c -> c.getName()).toList();
		if (names.containsAll(key) && !keys.contains(key))
			keys.add(key);
	}

	private List<ExportResult.Eligibility> eligibility(final Path path, final List<String> names,
			final List<List<String>> keys) {
		final List<ExportResult.Eligibility> result = new ArrayList<>();
		for (final ImportOperation operation : ImportOperation.values()) {
			for (final List<String> key : operation == ImportOperation.INSERT || keys.isEmpty()
					? List.of(List.<String>of())
					: keys) {
				final FileImport settings = new FileImport(client, path).into(binding.type());
				if (includeIdentity)
					settings.keepIdentity();
				if (!key.isEmpty() && (binding.table().getPrimaryKeyConstraint() == null || !key.equals(binding.table()
						.getPrimaryKeyConstraint().getColumns().stream().map(column -> column.getName()).toList())))
					settings.matchKey(key.toArray(String[]::new));
				List<String> blockers;
				try {
					final var check = new ImportColumns(binding, settings, operation);
					blockers = check
							.header(new ImportReader.Line(1, new ArrayList<Object>(names)), path.toString(), false)
							.stream().map(error -> error.toString()).toList();
				} catch (final ImportException | IllegalArgumentException failure) {
					blockers = List.of(failure.getMessage());
				}
				result.add(new ExportResult.Eligibility(operation, key, blockers));
			}
		}
		return result;
	}
}
