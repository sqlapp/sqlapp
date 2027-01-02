package dev.sqlapp.data.db.dialect.mdb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.spannm.jackcess.ColumnBuilder;
import io.github.spannm.jackcess.DataType;
import io.github.spannm.jackcess.Database.FileFormat;
import io.github.spannm.jackcess.DatabaseBuilder;
import io.github.spannm.jackcess.TableBuilder;
import io.github.spannm.jackcess.util.OleBlob;

/** OLE values read through JDBC are the data, not the blob key of UCanAccess. */
class MdbOleJdbcReadTest {

	@TempDir
	Path directory;

	@Test
	void getBytesReturnsPlainValuesAndEmbeddedFiles() throws Exception {
		final Path file = directory.resolve("ole.accdb");
		final byte[] plain = { 1, 2, 3, 0, -1 };
		final byte[] embedded = "embedded file".getBytes(StandardCharsets.US_ASCII);
		try (var database = DatabaseBuilder.create(FileFormat.V2010, file.toFile());
				OleBlob ole = new OleBlob.Builder().withSimplePackageBytes(embedded)
						.withSimplePackageFileName("a.txt").withSimplePackageFilePath("a.txt").toBlob()) {
			// UCanAccess extracts the embedded file only for tables with a primary key.
			final var table = new TableBuilder("FILES").addColumn(new ColumnBuilder("ID", DataType.LONG))
					.addColumn(new ColumnBuilder("DATA", DataType.OLE)).withPrimaryKey("ID").toTable(database);
			table.addRow(1, plain);
			table.addRow(2, ole);
		}
		try (var connection = DriverManager.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath());
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT DATA FROM FILES ORDER BY ID")) {
			assertTrue(rows.next());
			assertArrayEquals(plain, rows.getBytes(1));
			assertTrue(rows.next());
			assertArrayEquals(embedded, rows.getBytes(1));
		}
	}
}
