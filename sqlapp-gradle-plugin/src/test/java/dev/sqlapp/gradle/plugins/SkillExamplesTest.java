/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.testfixtures.ProjectBuilder;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.ColumnRenamesFile;
import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile;
import dev.sqlapp.data.db.command.migration.transfer.TransferJobConfigurationIO;

/**
 * Agents copy the examples of {@code skills/sqlapp} as they are, so every task,
 * property and page that the skill names must exist. Only an in-memory database
 * is used.
 */
class SkillExamplesTest {

	private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
	private static final Path SKILL = ROOT.resolve("skills/sqlapp");
	private static final String SITE = "https://sqlapp.dev/";
	private static final Pattern FENCE = Pattern.compile("(?m)^```(\\w*)\\n([\\s\\S]*?)^```$");
	private static final Pattern LINK = Pattern.compile("\\]\\(([^)#]+)(?:#[^)]*)?\\)");
	private static final Pattern GRADLEW = Pattern.compile("\\./gradlew ([a-zA-Z]+)");
	/** Tasks that an example registers itself, because the plugin does not. */
	private static final Pattern REGISTERED = Pattern.compile("tasks\\.register\\('([a-zA-Z]+)'");
	private static final Pattern FILE_NAME = Pattern.compile("^# \\S*/(\\w+\\.yaml)\\n");
	private static final Pattern START_WITH = Pattern.compile("`([a-z]+[A-Z]\\w*)`");

	@TempDir
	Path directory;

	@Test
	void groovyExamplesConfigureTheRealTasks() throws IOException {
		int examples = 0;
		for (final Path file : files()) {
			for (final String example : blocks(file, "groovy")) {
				configure(example, file);
				examples++;
			}
		}
		assertTrue(examples > 5, "examples were found: " + examples);
	}

	@Test
	void unknownPropertiesAreDetected() {
		assertThrows(AssertionError.class,
				() -> configure("tasks.named('exportSchemaXml') {\n    noSuchProperty = 1\n}\n", SKILL));
		assertThrows(AssertionError.class,
				() -> configure("tasks.named('exportSchemaXml') { dataSource {\n    noSuchProperty = 'a'\n} }\n", SKILL));
	}

	@Test
	void namedTasksExist() throws IOException {
		final Set<String> tasks = new TreeSet<>(project().getTasks().getNames());
		final Set<String> named = new TreeSet<>();
		for (final Path file : files()) {
			final String text = read(file);
			REGISTERED.matcher(text).results().forEach(m -> tasks.add(m.group(1)));
			GRADLEW.matcher(text).results().forEach(m -> named.add(m.group(1)));
			// The second column of the workflow table and of the task table names tasks.
			text.lines().filter(line -> line.startsWith("| ")).map(line -> line.split("\\|"))
					.filter(cells -> cells.length > 2 && !cells[2].contains("ReportFile"))
					.forEach(cells -> START_WITH.matcher(cells[2]).results().forEach(m -> named.add(m.group(1))));
		}
		named.remove("tasks");
		assertTrue(named.size() > 10, named.toString());
		named.removeAll(tasks);
		assertEquals(Set.of(), named, "tasks that the plugin does not register");
	}

	@Test
	void linksPointToExistingPages() throws IOException {
		final List<String> broken = new ArrayList<>();
		for (final Path file : files()) {
			final Matcher matcher = LINK.matcher(read(file));
			while (matcher.find()) {
				final String target = matcher.group(1);
				final Path path = target.startsWith(SITE)
						? ROOT.resolve(target.substring(SITE.length()).replaceFirst("\\.html$", ".md"))
						: file.getParent().resolve(target);
				if (!Files.isRegularFile(path)) {
					broken.add(file.getFileName() + ": " + target);
				}
			}
		}
		assertEquals(List.of(), broken);
	}

	@Test
	void configurationFilesAreReadable() throws IOException {
		final List<String> jobs = blocks(SKILL.resolve("references/cross-database-transfer.md"), "yaml");
		assertEquals(1, jobs.size());
		final Path job = Files.writeString(directory.resolve("transfer.yaml"), jobs.getFirst());
		assertEquals(2, new TransferJobConfigurationIO().read(job).configuration().tables().size());
		final List<String> renames = blocks(SKILL.resolve("references/schema-change.md"), "yaml");
		assertEquals(1, renames.size());
		final Path file = Files.writeString(directory.resolve("renames.yaml"), renames.getFirst());
		assertFalse(ColumnRenamesFile.read(file.toFile()).isEmpty());
		final List<String> policies = blocks(SKILL.resolve("references/maintenance.md"), "yaml");
		assertEquals(1, policies.size());
		final Path policy = Files.writeString(directory.resolve("maintenance.yaml"), policies.getFirst());
		final MaintenancePolicyFile.Policies read = MaintenancePolicyFile.read(policy.toFile());
		assertEquals(1, read.partitions().size());
		assertEquals(1, read.rowPurge().size());
	}

	/** The second run continues the keys of the first one. */
	@Test
	void generatorRulesInsertRows() throws IOException, SQLException {
		final Path rules = Files.createDirectory(directory.resolve("generator"));
		for (final String yaml : blocks(SKILL.resolve("references/test-data.md"), "yaml")) {
			final Matcher name = FILE_NAME.matcher(yaml);
			assertTrue(name.find(), yaml);
			Files.writeString(rules.resolve(name.group(1)), yaml);
		}
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:skill_examples");
		dataSource.setUser("sa");
		dataSource.setPassword("");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE CUSTOMERS (ID INT PRIMARY KEY, NAME VARCHAR(50) NOT NULL, EMAIL VARCHAR(100))");
			statement.execute("CREATE TABLE ORDERS (ID INT PRIMARY KEY, CUSTOMER_ID INT NOT NULL REFERENCES CUSTOMERS (ID), "
					+ "STATUS VARCHAR(10) NOT NULL, QUANTITY INT NOT NULL, ORDERED_AT TIMESTAMP NOT NULL)");
			for (int run = 1; run <= 2; run++) {
				final GenerateDataInsertCommand command = new GenerateDataInsertCommand();
				command.setDataSource(dataSource);
				command.setDirectory(rules.toFile());
				command.setIncludeSchemas("PUBLIC");
				command.setAllowCustomSqlHooks(false);
				command.setRandomSeed(42L);
				command.setBaseTime(LocalDateTime.of(2026, 1, 2, 3, 4));
				command.run();
				assertEquals(run * 100, maxId(statement, "CUSTOMERS"));
				assertEquals(run * 1000, maxId(statement, "ORDERS"));
			}
			statement.execute("SHUTDOWN");
		}
	}

	private static int maxId(final Statement statement, final String table) throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT COUNT(*), MAX(ID) FROM " + table)) {
			rs.next();
			assertEquals(rs.getInt(1), rs.getInt(2), table);
			return rs.getInt(2);
		}
	}

	private void configure(final String example, final Path file) {
		try {
			final Path script = Files.writeString(Files.createTempFile(directory, "example", ".gradle"), example);
			final Project project = project();
			project.apply(options -> options.from(script.toFile()));
			// Configuration blocks run when the task is created.
			project.getTasks().stream().forEach(Task::getName);
		} catch (final Exception e) {
			Throwable cause = e;
			while (cause.getCause() != null) {
				cause = cause.getCause();
			}
			throw new AssertionError(file.getFileName() + ": " + cause.getMessage() + "\n" + example, e);
		}
	}

	private Project project() {
		final Project project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build();
		project.getPluginManager().apply("dev.sqlapp.db");
		return project;
	}

	private static List<Path> files() throws IOException {
		try (Stream<Path> paths = Files.walk(SKILL)) {
			return paths.filter(path -> path.toString().endsWith(".md")).sorted().toList();
		}
	}

	private static List<String> blocks(final Path file, final String language) throws IOException {
		return FENCE.matcher(read(file)).results().filter(m -> language.equals(m.group(1))).map(m -> m.group(2)).toList();
	}

	private static String read(final Path file) throws IOException {
		return Files.readString(file).replace("\r\n", "\n");
	}
}
