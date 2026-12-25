/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.exceptions.SqlappException;

class ExceptionHierarchyTest {

	@Test
	void sqlappJdbcExceptionExtendsSqlappException() {
		final var ex = new SqlappJdbcException("boom");
		assertInstanceOf(SqlappException.class, ex);
	}

	@Test
	void importValidationExceptionExtendsImportException() {
		final var error = new ImportError("test.csv", 1L, "ID", "ID", ImportError.Code.INVALID_VALUE, "invalid", "x");
		final var report = new ImportReport("test.csv", ImportOperation.INSERT, List.of(error), 1L, true);
		final var ex = new ImportValidationException(report);
		assertInstanceOf(ImportException.class, ex);
		assertEquals(ImportException.Reason.VALIDATION, ex.getReason());
		assertEquals(report, ex.getReport());
	}

	@Test
	void exportExceptionAndBulkInputExceptionSerializeWithoutNonSerializableFields()
			throws IOException, ClassNotFoundException {
		final var exportEx = new ExportException(new IOException("disk full"), Path.of("partial.csv"));
		final var restoredExport = roundTrip(exportEx);
		assertNull(restoredExport.getPartialFile());

		final var error = new ImportError(null, 2L, "NAME", "NAME", ImportError.Code.NULL_VALUE, "required", null);
		final var bulkEx = new BulkInputException("bad row", ImportException.Reason.VALIDATION, null, null,
				List.of(error));
		final var restoredBulk = roundTrip(bulkEx);
		assertNull(restoredBulk.getErrors());
		assertEquals(ImportException.Reason.VALIDATION, restoredBulk.getReason());
	}

	@SuppressWarnings("unchecked")
	private static <T> T roundTrip(final T value) throws IOException, ClassNotFoundException {
		final var out = new ByteArrayOutputStream();
		try (var oos = new ObjectOutputStream(out)) {
			oos.writeObject(value);
		}
		try (var ois = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray()))) {
			return (T) ois.readObject();
		}
	}
}
