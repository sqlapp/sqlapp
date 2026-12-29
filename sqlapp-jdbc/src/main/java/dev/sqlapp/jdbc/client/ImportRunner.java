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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;

/** One validation or execution of a {@link FileImport}. */
final class ImportRunner {

	private static final class FilePlan {
		final FileImport.ResolvedFile file;
		final ImportReader.Line header;
		final ImportColumns columns;
		String fingerprint;

		FilePlan(final FileImport.ResolvedFile file, final ImportReader.Line header, final ImportColumns columns) {
			this.file = file;
			this.header = header;
			this.columns = columns;
		}
	}

	private final SqlappJdbcClient client;
	private final FileImport settings;
	private final ImportOperation operation;
	private final boolean forceStaging;
	private final List<FileImport.ResolvedFile> files;
	private final List<String> fileLabels;
	private final String reportFile;
	private final ImportFormat format;
	private final EntityBinding binding;
	private ImportColumns columns;
	private final ImportResult.State state = new ImportResult.State();
	private Dialect dialect;
	private BulkExecution execution;
	private final List<FilePlan> filePlans = new ArrayList<>();
	private List<ImportError> headerErrors;
	private ObjectImportRows objectRows;

	private boolean objectFormat() {
		return format == ImportFormat.JSONL || format == ImportFormat.YAML;
	}

	ImportRunner(final SqlappJdbcClient client, final FileImport settings, final ImportOperation operation) {
		this(client, settings, operation, false);
	}

	ImportRunner(final SqlappJdbcClient client, final FileImport settings, final ImportOperation operation,
			final boolean forceStaging) {
		this.client = client;
		this.settings = settings;
		this.operation = operation;
		this.forceStaging = forceStaging;
		this.files = settings.resolveFiles();
		this.fileLabels = files.stream().map(FileImport.ResolvedFile::label).toList();
		this.reportFile = settings.reportName(files);
		this.format = settings.format(files);
		if (format != ImportFormat.XLSX && settings.hasExcelOptions()) {
			throw new IllegalArgumentException("sheet, headerRow and rejectFormulas require XLSX");
		}
		if (format == ImportFormat.PARQUET && settings.isCharsetConfigured()) {
			throw new IllegalArgumentException("charset applies to text formats, not Parquet");
		}
		this.binding = client.binding(settings.type());
		settings.validateFileValues(binding, operation);
		if (settings.stagingTable() != null && settings.staging() == StagingMode.NONE) {
			throw new IllegalArgumentException("stagingTable contradicts StagingMode.NONE");
		}
		if (forceStaging && settings.staging() == StagingMode.NONE) {
			throw new IllegalArgumentException("withStaged/previewDiff contradicts StagingMode.NONE");
		}
		this.columns = new ImportColumns(binding, settings, operation);
		state.operation = operation;
		state.table = binding.tableIdentity();
		state.files = fileLabels;
		state.matchKey = columns.matchKey();
	}

	private ImportReader open(final Path path) throws IOException {
		final ImportReader reader = switch (format) {
		case CSV, TSV -> new DelimitedReader(path, settings.charset(), format);
		case XLSX -> new ExcelReader(path, settings);
		case JSONL, YAML -> new ObjectFileReader(path, settings, format);
		case PARQUET -> new ParquetImportReader(path);
		};
		return settings.evaluate(reader, binding, operation, objectFormat());
	}

	// ---- validation
	// ------------------------------------------------------------------

	ImportReport validate() {
		prepare(false);
		return check();
	}

	/**
	 * Reads headers of all files and selects the route, before any record is read.
	 */
	private void prepare(final boolean forWrite) {
		client.withConnection("import:" + state.table, forWrite, lease -> {
			final boolean owns = lease.ownsTransaction();
			if (forWrite && !owns && lease.connection().getAutoCommit()) {
				throw new ImportException(
						"An import on a borrowed connection requires auto-commit disabled so the"
								+ " caller controls the transaction; start a transaction before importing",
						ImportException.Reason.TRANSACTION_REQUIRED, null, null);
			}
			dialect = client.dialect(lease);
			if (objectFormat()) {
				headerErrors = List.of();
			} else {
				readHeaders();
			}
			if (headerErrors.isEmpty()) {
				execution = new BulkExecution(client, settings, operation, columns, state, dialect);
				execution.selectRoute(lease.connection(), owns, objectFormat(), forceStaging);
				if (objectFormat()) {
					objectRows = new ObjectImportRows(settings, files, reportFile, format, operation, binding, dialect,
							execution, state);
				}
			}
			return null;
		});
	}

	private void readHeaders() {
		final List<ImportError> errors = new ArrayList<>();
		filePlans.clear();
		ImportColumns primary = null;
		String primaryFile = null;
		Set<String> primaryWritten = null;
		for (final FileImport.ResolvedFile resolved : files) {
			if (errors.size() >= settings.maxErrors()) {
				break;
			}
			final String label = resolved.label();
			try (ImportReader reader = open(resolved.path())) {
				final ImportReader.Line header = reader.read();
				if (header == null) {
					errors.add(new ImportError(label, 1, null, null, ImportError.Code.MALFORMED,
							"The file has no column names; supply a header or at least one object record", null));
					continue;
				}
				final ImportColumns fileCols = primary == null ? columns
						: new ImportColumns(binding, settings, operation);
				final List<ImportError> fileErrors = fileCols.header(header, label, dialect);
				if (!fileErrors.isEmpty()) {
					errors.addAll(fileErrors);
					continue;
				}
				if (primary == null) {
					primary = fileCols;
					primaryFile = label;
					primaryWritten = new HashSet<>(fileCols.written());
					filePlans.add(new FilePlan(resolved, header, fileCols));
				} else {
					final Set<String> currentWritten = new HashSet<>(fileCols.written());
					if (!currentWritten.equals(primaryWritten)) {
						for (final String col : primary.written()) {
							if (!currentWritten.contains(col)) {
								errors.add(new ImportError(label, header.number(), null, col,
										ImportError.Code.MISSING_COLUMN,
										"Column is present in " + primaryFile + " but missing in this file", null));
							}
						}
						for (final String col : fileCols.written()) {
							if (!primaryWritten.contains(col)) {
								errors.add(
										new ImportError(label, header.number(), null, col,
												ImportError.Code.UNKNOWN_COLUMN, "Column is not present in "
														+ primaryFile + "; all files must have the same columns",
												null));
							}
						}
					} else {
						filePlans.add(new FilePlan(resolved, header, fileCols));
					}
				}
			} catch (final ImportReader.MalformedException e) {
				errors.add(malformed(label, e));
			} catch (final IOException e) {
				throw unreadable(resolved.path(), e);
			}
		}
		headerErrors = errors;
		if (primary != null) {
			columns = primary;
			state.writtenColumns = List.copyOf(columns.written());
			state.insertOnlyColumns = List.copyOf(columns.insertOnly());
			state.missingColumns = List.copyOf(columns.missing());
		}
	}

	private ImportException unreadable(final Path path, final IOException e) {
		return new ImportException("Cannot read " + path + ": " + e, ImportException.Reason.FILE, null, e);
	}

	private ImportError malformed(final String label, final ImportReader.MalformedException e) {
		return new ImportError(label, e.line(), null, null, ImportError.Code.MALFORMED, e.getMessage(), null);
	}

	private ImportReport check() {
		if (objectFormat()) {
			return objectRows.validate();
		}
		if (!headerErrors.isEmpty()) {
			return new ImportReport(reportFile, fileLabels, operation, limit(headerErrors), 0, false);
		}
		final List<ImportError> errors = new ArrayList<>();
		final Map<Object, InputValidator.KeyLocation> keys = new HashMap<>();
		long rows = 0;
		try (ImportValueValidator.Session valueSession = InputValidator.openSession(settings.valueValidator(), binding,
				operation)) {
			for (final FilePlan plan : filePlans) {
				final String label = plan.file.label();
				final EntityBinding.PropertyBinding[] active = InputValidator.activeProperties(plan.columns,
						valueSession);
				final InputValidator validator = new InputValidator(plan.columns, label, format == ImportFormat.PARQUET,
						null, keys, valueSession, active);
				final Table table = plan.columns.projection();
				try (ImportReader reader = open(plan.file.path())) {
					// The columns were assigned by the header that was read first.
					if (!plan.header.equals(reader.read())) {
						throw new ImportException(
								plan.file.path() + " changed while it was read; its header is different now",
								ImportException.Reason.FILE_CHANGED, null, null);
					}
					boolean eof = false;
					while (errors.size() < settings.maxErrors()) {
						final ImportReader.Line line = reader.read();
						if (line == null) {
							plan.fingerprint = reader.fingerprint();
							eof = true;
							break;
						}
						if (!ImportRows.isBlank(line, plan.columns)) {
							rows++;
							validator.check(line, table.newRow(), errors);
						}
					}
					if (!eof) {
						return new ImportReport(reportFile, fileLabels, operation, limit(errors), rows, false);
					}
				} catch (final ImportReader.MalformedException e) {
					errors.add(malformed(label, e));
					return new ImportReport(reportFile, fileLabels, operation, limit(errors), rows, false);
				} catch (final IOException e) {
					throw unreadable(plan.file.path(), e);
				}
			}
		}
		state.readRows = rows;
		return new ImportReport(reportFile, fileLabels, operation, errors, rows, true);
	}

	private List<ImportError> limit(final List<ImportError> errors) {
		return errors.subList(0, Math.min(errors.size(), settings.maxErrors()));
	}

	// ---- route
	// ---------------------------------------------------------------------------

	ImportResult run() {
		prepare(true);
		final ImportReport report = check();
		if (!report.isValid()) {
			throw client.exceptionTranslator().apply(new ImportValidationException(report));
		}
		if (objectFormat()) {
			return execution.run(objectRows);
		}
		final List<ImportRows.Part> parts = filePlans.stream()
				.map(plan -> new ImportRows.Part(() -> open(plan.file.path()), plan.columns, plan.fingerprint,
						plan.file.label()))
				.toList();
		return execution.run(new ImportRows(columns, parts, format == ImportFormat.PARQUET));
	}

	<R> R runStaged(final Function<? super StagedImport, ? extends R> work) {
		prepare(true);
		final ImportReport report = check();
		if (!report.isValid()) {
			throw client.exceptionTranslator().apply(new ImportValidationException(report));
		}
		final List<ImportRows.Part> parts = filePlans.stream()
				.map(plan -> new ImportRows.Part(() -> open(plan.file.path()), plan.columns, plan.fingerprint,
						plan.file.label()))
				.toList();
		return execution.runStaged(new ImportRows(columns, parts, format == ImportFormat.PARQUET), work);
	}
}
