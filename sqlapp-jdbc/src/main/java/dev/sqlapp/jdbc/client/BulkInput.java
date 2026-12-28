/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import dev.sqlapp.data.schemas.Column;

/**
 * Explicit single-pass Java bulk input. A terminal call consumes this builder,
 * even on failure. Column settings accept column or property names only when
 * they resolve to one column; conflicting names are refused.
 */
public final class BulkInput<T> extends InputSettings {
	private final SqlappJdbcClient client;
	private final EntityBinding binding;
	private Object source;
	private boolean used;
	private boolean closeSource;
	private boolean keepIdentity;
	private List<String> selected;
	private List<String> keys = List.of();
	private List<String> updates = List.of();
	private StagingMode staging = StagingMode.AUTO;
	private String stagingTable;
	private Integer maxKeys;

	BulkInput(final SqlappJdbcClient client, final EntityBinding binding) {
		this.client = client;
		this.binding = binding;
	}

	/**
	 * Borrow the Iterable; an acquired AutoCloseable iterator is owned and closed.
	 */
	public BulkInput<T> from(final Iterable<? extends T> input) {
		return source(input);
	}

	/**
	 * Transfer Stream ownership at terminal entry. Parallel streams are refused and
	 * closed.
	 */
	public BulkInput<T> from(final Stream<? extends T> input) {
		return source(input);
	}

	private BulkInput<T> source(final Object input) {
		open();
		if (source != null)
			throw new IllegalStateException("A bulk source is already configured");
		source = Objects.requireNonNull(input, "source");
		return this;
	}

	/** Also own and close an AutoCloseable Iterable (Stream is always owned). */
	public BulkInput<T> closeSource() {
		open();
		closeSource = true;
		return this;
	}

	public BulkInput<T> columns(final String... names) {
		open();
		selected = names(names);
		return this;
	}

	public BulkInput<T> matchKey(final String... names) {
		open();
		keys = names(names);
		return this;
	}

	public BulkInput<T> updateColumns(final String... names) {
		open();
		updates = names(names);
		return this;
	}

	public BulkInput<T> keepIdentity() {
		open();
		keepIdentity = true;
		return this;
	}

	public BulkInput<T> staging(final StagingMode mode) {
		open();
		staging = Objects.requireNonNull(mode);
		return this;
	}

	public BulkInput<T> stagingTable(final String name) {
		open();
		if (Objects.requireNonNull(name).isBlank())
			throw new IllegalArgumentException("stagingTable must not be blank");
		stagingTable = name;
		return this;
	}

	/** Bound duplicate tracking without evicting earlier keys. */
	public BulkInput<T> maxTrackedKeys(final int count) {
		open();
		if (count < 1)
			throw new IllegalArgumentException("maxTrackedKeys must be positive");
		maxKeys = count;
		return this;
	}

	public ImportResult insert() {
		return run(ImportOperation.INSERT);
	}

	public ImportResult update() {
		return run(ImportOperation.UPDATE);
	}

	public ImportResult merge() {
		return run(ImportOperation.MERGE);
	}

	private void open() {
		if (used)
			throw new IllegalStateException("Bulk input has already been consumed");
	}

	private static List<String> names(final String[] names) {
		final List<String> copy = List.of(names);
		if (copy.isEmpty() || copy.stream().anyMatch(String::isBlank))
			throw new IllegalArgumentException("Name at least one nonblank column");
		return copy;
	}

	private Column resolve(final String name) {
		final Column column = binding.inputColumn(name, "Java bulk input");
		if (column == null)
			throw new IllegalArgumentException("Unknown bulk column: " + name);
		return column;
	}

	private List<String> selection() {
		final List<Column> columns = selected != null ? selected.stream().map(this::resolve).toList()
				: binding.table().getColumns().stream().filter(column -> {
					final var property = binding.propertyForColumn(column.getName());
					return property != null && property.writable() && !column.isHidden() && property.audit() == null
							&& (column.isIdentity() ? keepIdentity : !property.generated());
				}).toList();
		for (final Column column : columns) {
			if (binding.propertyForColumn(column.getName()) == null)
				throw new IllegalArgumentException("Bulk column is not mapped: " + column.getName());
			if (binding.propertyForColumn(column.getName()).audit() != null)
				throw ImportColumns.unsupported(
						"The database sets audit column " + column.getName() + "; leave it out of the bulk columns");
			if (column.getArrayDimension() > 0)
				throw ImportColumns.unsupported("Java bulk array columns are not supported: " + column.getName());
		}
		return columns.stream().map(Column::getName).toList();
	}

	private ImportResult run(final ImportOperation operation) {
		open();
		used = true;
		if (source == null)
			throw new IllegalStateException("Supply a source with from(...)");
		final ImportResult.State state = new ImportResult.State();
		state.operation = operation;
		state.table = binding.tableIdentity();
		try (JavaRows rows = new JavaRows(source, closeSource, binding, state, maxKeys)) {
			if (stagingTable != null && staging == StagingMode.NONE)
				throw new IllegalArgumentException("stagingTable contradicts StagingMode.NONE");
			final ImportColumns columns = new ImportColumns(binding, this, operation);
			state.matchKey = columns.matchKey();
			final List<String> names = selection();
			final BulkExecution execution = client.withConnection("bulk:" + state.table, true, lease -> {
				if (!lease.ownsTransaction() && lease.connection().getAutoCommit()) {
					throw new BulkInputException(
							"Java bulk input requires auto-commit disabled on a borrowed connection",
							ImportException.Reason.TRANSACTION_REQUIRED, state.result(), null, List.of());
				}
				final var dialect = client.dialect(lease);
				final var errors = columns.header(new ImportReader.Line(1, new ArrayList<Object>(names)), "java",
						dialect);
				state.writtenColumns = List.copyOf(columns.written());
				state.insertOnlyColumns = List.copyOf(columns.insertOnly());
				state.missingColumns = List.copyOf(columns.missing());
				if (!errors.isEmpty())
					throw new BulkInputException("Invalid Java bulk columns: " + errors,
							ImportException.Reason.VALIDATION, state.result(), null, errors);
				rows.prepare(columns);
				final var shared = new BulkExecution(client, this, operation, columns, state, dialect);
				shared.selectRoute(lease.connection(), lease.ownsTransaction());
				return shared;
			});
			state.diagnostics.add(
					"Single-pass Java input: validation may fail after earlier writes; no replay or generated values");
			state.diagnostics.add("Duplicate tracking grows with distinct checked keys"
					+ (maxKeys == null ? "" : "; limit " + maxKeys));
			return execution.run(rows);
		} catch (final ImportException failure) {
			if (failure.getResult() != null)
				throw failure;
			throw new BulkInputException(failure.getMessage(), failure.getReason(), state.result(), failure, List.of());
		} finally {
			source = null;
		}
	}

	Map<String, ColumnRule> rules() {
		return Map.of();
	}

	Map<String, String> headers() {
		return Map.of();
	}

	Set<String> ignored() {
		return Set.of();
	}

	List<String> matchKey() {
		return keys;
	}

	List<String> updateColumns() {
		return updates;
	}

	boolean isKeepIdentity() {
		return keepIdentity;
	}

	StagingMode staging() {
		return staging;
	}

	String stagingTable() {
		return stagingTable;
	}

	Integer stagingCommitRows() {
		return null;
	}
}
