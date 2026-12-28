/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Schema-resolved named records across one or more files; omitted fields never
 * become NULL parameters.
 */
final class ObjectImportRows implements RowInput {

	private record Plan(ImportColumns columns, Table table, SqlNode node,
			EntityBinding.PropertyBinding[] activeProperties) {
	}

	private final FileImport settings;
	private final List<FileImport.ResolvedFile> files;
	private final List<String> fileLabels;
	private final String reportFile;
	private final ImportFormat format;
	private final ImportOperation operation;
	private final EntityBinding binding;
	private final Dialect dialect;
	private final BulkExecution execution;
	private final ImportResult.State state;
	/**
	 * Bound metadata/SQL memory even when every record has a different
	 * subset/order.
	 */
	private final Map<List<String>, Plan> plans = new LinkedHashMap<>(16, 0.75f, true) {
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(final Map.Entry<List<String>, Plan> eldest) {
			return size() > 64;
		}
	};
	private final List<String> fingerprints = new ArrayList<>();
	private ImportRows.ReadException failure;
	private boolean completed;

	ObjectImportRows(final FileImport settings, final List<FileImport.ResolvedFile> files, final String reportFile,
			final ImportFormat format, final ImportOperation operation, final EntityBinding binding,
			final Dialect dialect, final BulkExecution execution, final ImportResult.State state) {
		this.settings = settings;
		this.files = List.copyOf(files);
		this.fileLabels = files.stream().map(FileImport.ResolvedFile::label).toList();
		this.reportFile = reportFile;
		this.format = format;
		this.operation = operation;
		this.binding = binding;
		this.dialect = dialect;
		this.execution = execution;
		this.state = state;
	}

	private Plan plan(final ImportReader.Line line, final String fileLabel,
			final ImportValueValidator.Session valueSession, final List<ImportError> errors) {
		final List<String> names = line.names();
		final Plan known = plans.get(names);
		if (known != null)
			return known;
		final ImportColumns columns = new ImportColumns(binding, settings, operation);
		final var header = new ImportReader.Line(line.number(), new ArrayList<>(names));
		final List<ImportError> issues = columns.objectHeader(header, fileLabel, dialect);
		if (!issues.isEmpty()) {
			errors.addAll(issues);
			return null;
		}
		execution.verifyVariableColumns(columns);
		final SqlNode node = operation == ImportOperation.UPDATE && columns.updates().isEmpty() ? null
				: ImportBatch.node(dialect, columns, operation);
		final EntityBinding.PropertyBinding[] active = InputValidator.activeProperties(columns, valueSession);
		final Plan resolved = new Plan(columns, columns.projection(), node, active);
		plans.put(names, resolved);
		return resolved;
	}

	ImportReport validate() {
		final List<ImportError> errors = new ArrayList<>();
		final Map<Object, InputValidator.KeyLocation> keys = new HashMap<>();
		final Set<String> written = new LinkedHashSet<>();
		final Set<String> insertOnly = new LinkedHashSet<>();
		final Set<String> seenHeaders = new HashSet<>();
		fingerprints.clear();
		plans.clear();
		long count = 0;
		boolean complete = true;
		try (ImportValueValidator.Session valueSession = InputValidator.openSession(settings.valueValidator(), binding,
				operation)) {
			for (final FileImport.ResolvedFile resolved : files) {
				final String label = resolved.label();
				try (var reader = settings.evaluate(new ObjectFileReader(resolved.path(), settings, format),
						binding, operation, true)) {
					boolean eof = false;
					while (errors.size() < settings.maxErrors()) {
						final ImportReader.Line line = reader.read();
						if (line == null) {
							fingerprints.add(reader.fingerprint());
							eof = true;
							break;
						}
						count++;
						line.names().forEach(name -> seenHeaders.add(name.strip().toLowerCase(Locale.ROOT)));
						final Plan plan = plan(line, label, valueSession, errors);
						if (plan == null)
							continue;
						written.addAll(plan.columns().written());
						insertOnly.addAll(plan.columns().insertOnly());
						new InputValidator(plan.columns(), label, false, null, keys, valueSession,
								plan.activeProperties()).check(line, plan.table().newRow(), errors);
					}
					if (!eof) {
						complete = false;
						break;
					}
				} catch (final ImportReader.MalformedException e) {
					errors.add(new ImportError(label, e.line(), null, null, ImportError.Code.MALFORMED, e.getMessage(),
							null));
					complete = false;
					break;
				} catch (final IOException e) {
					throw new ImportException("Cannot read " + resolved.path(), ImportException.Reason.FILE, null, e);
				}
			}
		}
		if (complete) {
			for (final String header : settings.headers().keySet()) {
				if (!seenHeaders.contains(header))
					errors.add(new ImportError(reportFile, 1, header, null, ImportError.Code.MISSING_COLUMN,
							"mapColumn names a field absent from every record", null));
			}
		}
		state.readRows = count;
		state.writtenColumns = inSchemaOrder(written);
		state.insertOnlyColumns = inSchemaOrder(insertOnly);
		state.missingColumns = binding.table().getColumns().stream()
				.filter(c -> !c.isHidden() && !EntityBinding.isReadOnlyColumn(c) && !written.contains(c.getName()))
				.map(Column::getName).toList();
		return new ImportReport(reportFile, fileLabels, operation,
				errors.subList(0, Math.min(errors.size(), settings.maxErrors())), count, complete);
	}

	private List<String> inSchemaOrder(final Set<String> names) {
		return binding.table().getColumns().stream().map(Column::getName).filter(names::contains).toList();
	}

	@Override
	public boolean hasVariableColumns() {
		return true;
	}

	@Override
	public Table table() {
		return binding.table();
	}

	@Override
	public Long executeBatches(final Connection connection) throws SQLException {
		String currentFile = reportFile;
		try (var batch = new ImportBatch(dialect)) {
			for (int i = 0; i < files.size(); i++) {
				final FileImport.ResolvedFile resolved = files.get(i);
				currentFile = resolved.label();
				try (var reader = settings.evaluate(new ObjectFileReader(resolved.path(), settings, format),
						binding, operation, true)) {
					ImportReader.Line line;
					while ((line = reader.read()) != null) {
						final List<ImportError> errors = new ArrayList<>();
						final Plan plan;
						try {
							plan = plan(line, currentFile, null, errors);
						} catch (final ImportException e) {
							throw changed(currentFile, e);
						}
						if (plan == null)
							throw changed(currentFile, null);
						final Row row = plan.table().newRow();
						new InputValidator(plan.columns(), currentFile, false, null, null).check(line, row, errors);
						if (!errors.isEmpty())
							throw changed(currentFile, null);
						if (plan.node() != null)
							batch.add(connection, plan.node().eval(row, SqlEvaluationOptions.of(dialect)));
					}
					if (!reader.fingerprint().equals(fingerprints.get(i)))
						throw changed(currentFile, null);
				}
			}
			final Long affected = batch.finish();
			completed = true;
			return affected;
		} catch (final ImportReader.MalformedException e) {
			throw changed(currentFile, e);
		} catch (final IOException e) {
			failure = new ImportRows.ReadException("Cannot read " + currentFile, false, e);
			throw failure;
		}
	}

	private ImportRows.ReadException changed(final String file, final Exception cause) {
		failure = new ImportRows.ReadException(file + " changed between validation and loading; import it again", true,
				cause);
		return failure;
	}

	@Override
	public RuntimeException failure() {
		return failure;
	}

	@Override
	public ImportException.Reason failureReason() {
		return failure != null && failure.changed() ? ImportException.Reason.FILE_CHANGED : ImportException.Reason.FILE;
	}

	@Override
	public void complete() {
		if (failure != null)
			throw failure;
		if (!completed)
			throw changed(reportFile, null);
	}
}
