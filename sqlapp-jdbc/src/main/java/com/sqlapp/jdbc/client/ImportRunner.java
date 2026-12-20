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

package com.sqlapp.jdbc.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.schemas.rowiterator.ParquetTableIO;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Table;

/** One validation or execution of a {@link FileImport}. */
final class ImportRunner {

	private final SqlappJdbcClient client;
	private final FileImport settings;
	private final ImportOperation operation;
	private final ImportFormat format;
	private final String file;
	private final ImportColumns columns;
	private final ImportResult.State state = new ImportResult.State();
	private Dialect dialect;
	private BulkExecution execution;
	private ImportReader.Line header;
	private List<ImportError> headerErrors;
	private String fingerprint;
	private ObjectImportRows objectRows;

	private boolean objectFormat() {
		return format == ImportFormat.JSONL || format == ImportFormat.YAML;
	}

	ImportRunner(final SqlappJdbcClient client, final FileImport settings, final ImportOperation operation) {
		this.client = client;
		this.settings = settings;
		this.operation = operation;
		this.file = String.valueOf(settings.path().getFileName());
		this.format = settings.format();
		if (format != ImportFormat.XLSX && settings.hasExcelOptions()) {
			throw new IllegalArgumentException("sheet, headerRow and rejectFormulas require XLSX");
		}
		if (format == ImportFormat.PARQUET && settings.isCharsetConfigured()) {
			throw new IllegalArgumentException("charset applies to text formats, not Parquet");
		}
		if (format == ImportFormat.PARQUET) {
			try {
				ParquetTableIO.requireAvailable();
			} catch (final IllegalStateException e) {
				throw new ImportException(e.getMessage(), ImportException.Reason.UNSUPPORTED, null, e);
			}
		}
		final EntityBinding binding = client.binding(settings.type());
		if (settings.stagingTable() != null && settings.staging() == StagingMode.NONE) {
			throw new IllegalArgumentException("stagingTable contradicts StagingMode.NONE");
		}
		this.columns = new ImportColumns(binding, settings, operation);
		state.operation = operation;
		state.table = binding.tableIdentity();
		state.matchKey = columns.matchKey();
	}

	private ImportReader open() throws IOException {
		return switch (format) {
		case CSV, TSV -> new DelimitedReader(settings.path(), settings.charset(), format);
		case XLSX -> new ExcelReader(settings);
		case JSONL, YAML -> new ObjectFileReader(settings);
		case PARQUET -> new ParquetImportReader(settings.path());
		};
	}

	// ---- validation
	// ------------------------------------------------------------------

	ImportReport validate() {
		prepare(false);
		return check();
	}

	/** Reads the header and selects the route, before any record is read. */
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
			if (objectFormat())
				headerErrors = List.of();
			else
				readHeader();
			if (headerErrors.isEmpty()) {
				execution = new BulkExecution(client, settings, operation, columns, state, dialect);
				execution.selectRoute(lease.connection(), owns, objectFormat());
				if (objectFormat())
					objectRows = new ObjectImportRows(settings, operation, columns.binding(), dialect, execution,
							state);
			}
			return null;
		});
	}

	private void readHeader() {
		try (ImportReader reader = open()) {
			header = reader.read();
			headerErrors = header == null
					? List.of(new ImportError(file, 1, null, null, ImportError.Code.MALFORMED,
							"The file has no column names; supply a header or at least one object record", null))
					: columns.header(header, file, dialect);
		} catch (final ImportReader.MalformedException e) {
			headerErrors = List.of(malformed(e));
		} catch (final IOException e) {
			throw unreadable(e);
		}
		state.writtenColumns = List.copyOf(columns.written());
		state.insertOnlyColumns = List.copyOf(columns.insertOnly());
		state.missingColumns = List.copyOf(columns.missing());
	}

	private ImportException unreadable(final IOException e) {
		return new ImportException("Cannot read " + settings.path() + ": " + e, ImportException.Reason.FILE, null, e);
	}

	private ImportError malformed(final ImportReader.MalformedException e) {
		return new ImportError(file, e.line(), null, null, ImportError.Code.MALFORMED, e.getMessage(), null);
	}

	private ImportReport check() {
		if (objectFormat())
			return objectRows.validate();
		if (!headerErrors.isEmpty()) {
			return new ImportReport(file, operation, limit(headerErrors), 0, false);
		}
		final List<ImportError> errors = new ArrayList<>();
		final InputValidator validator = new InputValidator(columns, file, format == ImportFormat.PARQUET, null);
		final Table table = columns.projection();
		long rows = 0;
		try (ImportReader reader = open()) {
			// The columns were assigned by the header that was read first.
			if (!header.equals(reader.read())) {
				throw new ImportException(settings.path() + " changed while it was read; its header is different now",
						ImportException.Reason.FILE_CHANGED, null, null);
			}
			while (errors.size() < settings.maxErrors()) {
				final ImportReader.Line line = reader.read();
				if (line == null) {
					fingerprint = reader.fingerprint();
					state.readRows = rows;
					return new ImportReport(file, operation, errors, rows, true);
				}
				if (!ImportRows.isBlank(line, columns)) {
					rows++;
					validator.check(line, table.newRow(), errors);
				}
			}
		} catch (final ImportReader.MalformedException e) {
			errors.add(malformed(e));
		} catch (final IOException e) {
			throw unreadable(e);
		}
		return new ImportReport(file, operation, limit(errors), rows, false);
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
		return execution.run(objectFormat() ? objectRows
				: new ImportRows(this::open, columns, fingerprint, file, format == ImportFormat.PARQUET));
	}
}
