package dev.sqlapp.maven;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;

import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlappMojoTest {
	private static final String URL = "jdbc:hsqldb:mem:maven_plugin";

	@TempDir
	Path directory;

	@BeforeEach
	void createTables() throws Exception {
		try (var connection = DriverManager.getConnection(URL, "SA", ""); var statement = connection.createStatement()) {
			statement.execute("DROP SCHEMA PUBLIC CASCADE");
			statement.execute("CREATE TABLE CUSTOMER (ID INT PRIMARY KEY, NAME VARCHAR(20))");
			statement.execute("CREATE TABLE ORDERS (ID INT PRIMARY KEY, CUSTOMER_ID INT REFERENCES CUSTOMER(ID))");
			statement.execute("INSERT INTO CUSTOMER VALUES (1, 'row-value')");
		}
	}

	@Test
	void exportsTheSchemaAndGeneratesHtml() throws Exception {
		final var export = export();
		export.jdbcUrl = URL;
		export.username = "SA";
		export.execute();
		final Path xml = directory.resolve("Catalog.xml");
		final String text = Files.readString(xml);
		assertTrue(text.contains("CUSTOMER") && text.contains("ORDERS"));
		assertFalse(text.contains("row-value"));

		final var html = html(xml.toFile());
		html.locale = "ja";
		html.execute();
		assertTrue(Files.isRegularFile(directory.resolve("html/index.html")));
	}

	@Test
	void readsSettingsFilesAndFilters() throws Exception {
		final Path settings = Files.writeString(directory.resolve("datasource.yaml"),
				"jdbcUrl: " + URL + "\nusername: SA\n");
		final var export = export();
		export.dataSourceFiles = List.of(settings.toFile());
		export.includeTables = List.of("CUSTOMER");
		export.dumpRows = true;
		export.outputFileName = "customer.xml";
		export.execute();
		final String text = Files.readString(directory.resolve("customer.xml"));
		assertTrue(text.contains("row-value"));
		assertFalse(text.contains("name=\"ORDERS\""));
	}

	@Test
	void passesDialectOptionsToTheDialect() throws Exception {
		final Path settings = Files.writeString(directory.resolve("datasource.yaml"),
				"jdbcUrl: " + URL + "\nusername: SA\ndialect.oracle.maxStringSize: STANDARD\n");
		final var export = export();
		export.dataSourceFiles = List.of(settings.toFile());
		// HSQLDB rejects the option of another product, so the option has arrived.
		assertTrue(assertThrows(MojoExecutionException.class, export::execute).getMessage()
				.contains("oracle.maxStringSize"));
	}

	@Test
	void explainsMissingConfiguration() {
		final var noDatabase = assertThrows(MojoExecutionException.class, () -> export().execute());
		assertTrue(noDatabase.getMessage().contains("sqlapp.jdbcUrl"));

		final var export = export();
		export.jdbcUrl = URL;
		export.passwordEnv = "SQLAPP_MAVEN_TEST_UNSET";
		assertTrue(assertThrows(MojoExecutionException.class, export::execute).getMessage()
				.contains("SQLAPP_MAVEN_TEST_UNSET"));

		final var html = html(directory.resolve("missing.xml").toFile());
		assertTrue(assertThrows(MojoExecutionException.class, html::execute).getMessage().contains("exportSchemaXml"));
	}

	@Test
	void skipDoesNothing() throws Exception {
		final var export = export();
		export.skip = true;
		export.execute();
		assertFalse(Files.exists(directory.resolve("Catalog.xml")));
	}

	private ExportSchemaXmlMojo export() {
		final var mojo = new ExportSchemaXmlMojo();
		mojo.target = "catalog";
		mojo.outputDirectory = directory.toFile();
		return mojo;
	}

	private GenerateHtmlDocsMojo html(final File targetFile) {
		final var mojo = new GenerateHtmlDocsMojo();
		mojo.targetFile = targetFile;
		mojo.outputDirectory = directory.resolve("html").toFile();
		return mojo;
	}
}
