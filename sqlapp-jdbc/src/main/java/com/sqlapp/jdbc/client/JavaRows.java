/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;

/** One-shot adapter. Owns its iterator/Stream and never reuses a Schema Row. */
final class JavaRows implements RowInput, AutoCloseable {
	private final Object source;
	private final boolean closeSource;
	private final EntityBinding binding;
	private final ImportResult.State state;
	private final Integer maxKeys;
	private ImportColumns columns;
	private InputValidator validator;
	private Table table;
	private Iterator<?> iterator;
	private boolean started;
	private boolean exhausted;
	private boolean closed;
	private RuntimeException failure;
	private boolean closeFailure;
	private ImportException.Reason reason = ImportException.Reason.SOURCE;
	private List<ImportError> errors = List.of();

	JavaRows(final Object source, final boolean closeSource, final EntityBinding binding,
			final ImportResult.State state, final Integer maxKeys) {
		this.source = source;
		this.closeSource = closeSource;
		this.binding = binding;
		this.state = state;
		this.maxKeys = maxKeys;
	}

	void prepare(final ImportColumns columns) {
		if (source instanceof Stream<?> stream && stream.isParallel())
			throw new IllegalArgumentException("Java bulk input requires a sequential Stream");
		if (closeSource && !(source instanceof AutoCloseable))
			throw new IllegalArgumentException("closeSource requires an AutoCloseable Iterable");
		this.columns = columns;
		this.validator = new InputValidator(columns, "java", true, maxKeys);
		this.table = columns.projection();
		table.setRowIteratorHandler(ignored -> iterator());
	}

	public Table table() {
		return table;
	}

	public RuntimeException failure() {
		return failure;
	}

	public RuntimeException failure(final Throwable primary) {
		if (!closeFailure)
			return failure;
		final var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
		for (Throwable cause = primary; cause != null && seen.add(cause); cause = cause.getCause()) {
			if (cause == failure)
				return failure;
		}
		return null; // A close failure suppressed on an earlier JDBC failure must not replace it.
	}

	public ImportException.Reason failureReason() {
		return reason;
	}

	public ImportException exception(final String message, final ImportException.Reason reason,
			final ImportResult result, final Throwable cause) {
		return new BulkInputException(message, reason, result, cause, errors);
	}

	private RuntimeException fail(final String message, final Throwable cause, final ImportException.Reason reason,
			final List<ImportError> errors) {
		if (failure == null) {
			failure = new IllegalStateException(message, cause);
			this.reason = reason;
			this.errors = List.copyOf(errors);
		}
		return failure;
	}

	private Iterator<Row> iterator() {
		if (started || closed)
			throw fail("Java bulk input cannot be replayed", null, ImportException.Reason.SOURCE, List.of());
		started = true;
		try {
			iterator = source instanceof Stream<?> stream ? stream.iterator() : ((Iterable<?>) source).iterator();
			if (iterator == null)
				throw new IllegalStateException("Source returned a null iterator");
		} catch (final RuntimeException e) {
			throw fail("Cannot open Java bulk input iterator", e, ImportException.Reason.SOURCE, List.of());
		}
		return new Rows();
	}

	private final class Rows implements Iterator<Row>, AutoCloseable {
		private Row next;

		public boolean hasNext() {
			if (failure != null)
				throw failure;
			if (next != null)
				return true;
			if (closed || exhausted)
				return false;
			try {
				if (!iterator.hasNext()) {
					exhausted = true;
					return false;
				}
				final Object entity = iterator.next();
				state.readRows++;
				if (entity == null || !binding.type().isInstance(entity)) {
					final var error = new ImportError("java", state.readRows, null, null,
							ImportError.Code.INVALID_VALUE, "Expected a non-null " + binding.type().getName(), null);
					throw fail("Invalid Java record " + state.readRows, null, ImportException.Reason.VALIDATION,
							List.of(error));
				}
				final List<Object> values = new ArrayList<>(columns.fields().size());
				for (final var field : columns.fields()) {
					values.add(binding.propertyForColumn(field.column().getName()).get(entity));
				}
				final Row row = table.newRow();
				final List<ImportError> found = new ArrayList<>();
				validator.check(new ImportReader.Line(state.readRows, values), row, found);
				if (!found.isEmpty())
					throw fail("Invalid Java record " + state.readRows + ": " + found, null,
							ImportException.Reason.VALIDATION, found);
				next = row;
				return true;
			} catch (final RuntimeException e) {
				throw fail("Java source or getter failed after " + state.readRows + " records", e,
						ImportException.Reason.SOURCE, List.of());
			}
		}

		public Row next() {
			if (!hasNext())
				throw new NoSuchElementException();
			final Row row = next;
			next = null;
			return row;
		}

		public void close() {
			next = null;
			JavaRows.this.close();
		}
	}

	public void complete() {
		if (failure != null)
			throw failure;
		if (!exhausted)
			throw fail("Bulk executor did not consume the complete Java input", null, ImportException.Reason.SOURCE,
					List.of());
		close();
		if (failure != null)
			throw failure;
	}

	public void close() {
		if (closed)
			return;
		closed = true;
		Throwable closing = null;
		if (iterator instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (final Throwable e) {
				closing = e;
			}
		}
		if ((source instanceof Stream<?> || closeSource) && source != iterator
				&& source instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (final Throwable e) {
				if (closing == null)
					closing = e;
				else if (closing != e)
					closing.addSuppressed(e);
			}
		}
		if (closing != null) {
			if (closing instanceof Error error)
				throw error;
			if (failure != null) {
				if (failure != closing)
					failure.addSuppressed(closing);
			} else {
				closeFailure = true;
				throw fail("Cannot close Java bulk source", closing, ImportException.Reason.SOURCE, List.of());
			}
		}
	}
}
