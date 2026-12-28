/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Verifies partition maintenance against the official AlloyDB Omni container
 * engine (15, 16 and 17): dialect identification, partition creation, moving
 * rows out of a default partition, {@code DETACH} / {@code DETACH CONCURRENTLY}
 * / {@code FINALIZE}, {@code ARCHIVE} and {@code DROP}. Managed Google Cloud
 * AlloyDB remains outside this container matrix.
 */
class AlloyDBOmniPartitionMaintenanceDockerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

	private static final Set<MaintenanceOperation> RETIREMENT_OPS = Set.of(MaintenanceOperation.PARTITION_DETACH,
			MaintenanceOperation.DETACHED_TABLE_ARCHIVE, MaintenanceOperation.DETACHED_TABLE_DROP);

	private static final PostgreSQLContainer OMNI = new PostgreSQLContainer(
			DockerImageName.parse(System.getProperty("sqlapp.test.alloydb.image", "google/alloydbomni:17.9.0"))
					.asCompatibleSubstituteFor("postgres"))
			.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() throws Exception {
		OMNI.start();
		try (Connection connection = OMNI.createConnection("")) {
			int expected = Integer.parseInt(System.getProperty("sqlapp.test.alloydb.expectedEngineMajor", "17"));
			assertEquals(expected, connection.getMetaData().getDatabaseMajorVersion());
		}
	}

	@AfterAll
	static void stop() {
		OMNI.stop();
	}

	private static PGSimpleDataSource dataSource() {
		PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl(OMNI.getJdbcUrl());
		dataSource.setUser(OMNI.getUsername());
		dataSource.setPassword(OMNI.getPassword());
		return dataSource;
	}

	private static LocalDate thisMonth() {
		return LocalDate.now(TOKYO).withDayOfMonth(1);
	}

	private static String partitionName(String table, LocalDate month) {
		return table + "_p" + MONTH.format(month);
	}

	private static long count(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static String schemaOf(Connection connection, String table) throws SQLException {
		return query(connection, "SELECT n.nspname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE c.relname = '" + table + "'");
	}

	private static void execute(Connection connection, String... statements) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			for (String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private File writePolicy(String name, String yaml) throws Exception {
		Path file = directory.resolve("policy-" + name + ".yaml");
		Files.writeString(file, yaml, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private ApplyMaintenanceCommand applyCommand(PGSimpleDataSource dataSource, File policy,
			Set<MaintenanceOperation> allowed, Duration lockTimeout) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowedOperations(allowed);
		command.setLockTimeout(lockTimeout);
		return command;
	}

	private PartitionParentApplyResult apply(PGSimpleDataSource dataSource, File policy,
			Set<MaintenanceOperation> allowed, Duration lockTimeout) {
		ApplyMaintenanceCommand command = applyCommand(dataSource, policy, allowed, lockTimeout);
		command.run();
		return command.getPartitionResult().results().getFirst();
	}

	private PartitionParentApplyResult applyExpectingFailure(PGSimpleDataSource dataSource, File policy,
			Set<MaintenanceOperation> allowed, Duration lockTimeout) {
		ApplyMaintenanceCommand command = applyCommand(dataSource, policy, allowed, lockTimeout);
		assertThrows(CommandException.class, command::run);
		return command.getPartitionResult().results().getFirst();
	}

	private void ageRecords() throws Exception {
		try (Stream<Path> files = Files.walk(directory.resolve("runs"))) {
			for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
				String json = Files.readString(file, StandardCharsets.UTF_8);
				Files.writeString(file,
						json.replaceAll("\"confirmedAt\" : \"[^\"]+\"", "\"confirmedAt\" : \"2025-01-01T00:00:00Z\""),
						StandardCharsets.UTF_8);
			}
		}
	}

	@Test
	void identifiesAlloyDbDialectAndSupportsPartitionMaintenance() throws Exception {
		try (Connection connection = OMNI.createConnection("")) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(AlloyDB.class, dialect);
			assertEquals("AlloyDB", dialect.getProductName());
			assertNotNull(dialect.createPartitionDdlFactory());
			assertNotNull(dialect.createPartitionInspector());
			assertNotNull(dialect.createPartitionApplySupport());
			assertNotNull(dialect.createRowPurgeSupport());
		}
	}

	@Test
	void createsPartitionsAndMovesRowsOutOfDefaultPartition() throws Exception {
		PGSimpleDataSource dataSource = dataSource();
		LocalDate month = thisMonth();
		String table = "omni_default_rows";
		try (Connection connection = dataSource.getConnection()) {
			LocalDate old = month.minusYears(1);
			execute(connection,
					"CREATE TABLE public." + table
							+ " (id bigint GENERATED BY DEFAULT AS IDENTITY, created date NOT NULL,"
							+ " note text DEFAULT 'n' CHECK (note <> '')) PARTITION BY RANGE (created)",
					"CREATE INDEX " + table + "_created ON public." + table + " (created)",
					"CREATE TABLE public." + partitionName(table, old) + " PARTITION OF public." + table
							+ " FOR VALUES FROM ('" + old + "') TO ('" + old.plusMonths(1) + "')",
					"CREATE TABLE public." + table + "_default PARTITION OF public." + table + " DEFAULT");
			for (LocalDate day : List.of(month, month.plusDays(1), month.plusDays(2), month.plusMonths(1),
					month.plusMonths(1).plusDays(3), month.plusYears(2))) {
				execute(connection, "INSERT INTO public." + table + " (created) VALUES ('" + day + "')");
			}

			File policy = writePolicy(table, """
					partitions:
					  - id: %s
					    table: public.%s
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    defaultPartition:
					      moveRows: true
					      maxRows: 10
					""".formatted(table, table));

			PlanMaintenanceCommand plan = new PlanMaintenanceCommand();
			plan.setDataSource(dataSource);
			plan.setPolicyFile(policy);
			plan.setRunDirectory(directory.resolve("runs").toFile());
			plan.run();
			assertEquals(PartitionPolicyResult.Status.CHANGES, plan.getPartitionResult().results().getFirst().status());

			PartitionParentApplyResult applied = apply(dataSource, policy,
					Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE), Duration.ofMillis(500));
			assertEquals(Status.APPLIED, applied.status(), applied.message());
			assertEquals(3L, count(connection, "SELECT count(*) FROM public." + partitionName(table, month)));
			assertEquals(2L,
					count(connection, "SELECT count(*) FROM public." + partitionName(table, month.plusMonths(1))));
			assertEquals(1L, count(connection, "SELECT count(*) FROM public." + table + "_default"));
		}
	}

	@Test
	void detachesArchivesAndDropsExpiredPartitions() throws Exception {
		PGSimpleDataSource dataSource = dataSource();
		LocalDate month = thisMonth();
		String table = "omni_retire";
		LocalDate oldest = month.minusMonths(4);
		LocalDate secondOldest = month.minusMonths(3);
		try (Connection connection = dataSource.getConnection()) {
			execute(connection, "CREATE SCHEMA IF NOT EXISTS archive",
					"CREATE TABLE public." + table
							+ " (id int NOT NULL, created date NOT NULL, note text) PARTITION BY RANGE (created)");
			for (int offset = -4; offset <= 1; offset++) {
				LocalDate from = month.plusMonths(offset);
				LocalDate to = from.plusMonths(1);
				String name = partitionName(table, from);
				execute(connection,
						"CREATE TABLE public." + name + " PARTITION OF public." + table + " FOR VALUES FROM ('" + from
								+ "') TO ('" + to + "')",
						"ALTER TABLE public." + name + " ADD CONSTRAINT " + name + "_pkey PRIMARY KEY (id)",
						"INSERT INTO public." + table + " VALUES (" + (offset + 10) + ", '" + from + "', 'n')");
			}

			File policy = writePolicy(table, """
					partitions:
					  - id: %s
					    table: public.%s
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      archive:
					        schema: archive
					      drop:
					        after:
					          months: 3
					""".formatted(table, table));

			String oldestName = partitionName(table, oldest);
			String secondOldestName = partitionName(table, secondOldest);

			PartitionParentApplyResult first = apply(dataSource, policy, RETIREMENT_OPS, Duration.ofMillis(500));
			assertEquals(PartitionExpiryResult.Status.APPLIED, first.expiry().status(), first.expiry().message());
			assertEquals(PartitionExpiryResult.Status.NO_CHANGE, first.archive().status(), first.archive().message());
			assertEquals("public", schemaOf(connection, oldestName));

			PartitionParentApplyResult second = apply(dataSource, policy, RETIREMENT_OPS, Duration.ofMillis(500));
			assertEquals(PartitionExpiryResult.Status.APPLIED, second.archive().status(), second.archive().message());
			assertEquals("archive", schemaOf(connection, oldestName));
			assertEquals("archive", schemaOf(connection, oldestName + "_pkey"));
			assertEquals(1L, count(connection, "SELECT count(*) FROM archive." + oldestName));
			assertEquals(PartitionExpiryResult.Status.NO_CHANGE, second.drop().status(), second.drop().message());

			ageRecords();
			PartitionParentApplyResult third = apply(dataSource, policy, RETIREMENT_OPS, Duration.ofMillis(500));
			assertEquals(PartitionExpiryResult.Status.APPLIED, third.archive().status(), third.archive().message());
			assertEquals("archive", schemaOf(connection, secondOldestName));
			assertEquals(PartitionExpiryResult.Status.APPLIED, third.drop().status(), third.drop().message());
			assertEquals(List.of("DROP TABLE archive." + oldestName + " RESTRICT"), third.drop().executedSql());
			assertNull(schemaOf(connection, oldestName));
			assertEquals(0L, count(connection, "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory'"));
		}
	}

	@Test
	void detachesConcurrentlyAndFinalizesPendingDetach() throws Exception {
		PGSimpleDataSource dataSource = dataSource();
		LocalDate month = thisMonth();
		LocalDate old = month.minusMonths(6);
		try (Connection connection = dataSource.getConnection()) {
			for (String table : List.of("omni_calm", "omni_busy")) {
				execute(connection,
						"CREATE TABLE public." + table
								+ " (id int NOT NULL, created date NOT NULL) PARTITION BY RANGE (created)",
						"CREATE TABLE public." + table + "_old PARTITION OF public." + table + " FOR VALUES FROM ('"
								+ old + "') TO ('" + old.plusMonths(1) + "')",
						"INSERT INTO public." + table + " VALUES (1, '" + old + "')");
			}

			String template = """
					partitions:
					  - id: %s
					    table: public.%s
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    retention:
					      months: 3
					    expiry:
					      action: DETACH
					      mode: CONCURRENTLY
					      finalizePending: true
					""";
			File calmPolicy = writePolicy("omni_calm", template.formatted("omni_calm", "omni_calm"));
			File busyPolicy = writePolicy("omni_busy", template.formatted("omni_busy", "omni_busy"));

			Set<MaintenanceOperation> detachOnly = Set.of(MaintenanceOperation.PARTITION_DETACH);
			PartitionParentApplyResult calm = apply(dataSource, calmPolicy, detachOnly, Duration.ofMillis(500));
			assertEquals(Status.APPLIED, calm.status(), calm.message());
			assertEquals(PartitionExpiryResult.Status.APPLIED, calm.expiry().status(), calm.expiry().message());
			assertEquals(0L,
					count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = 'public.omni_calm_old'::regclass"));

			// Create current/future partitions first so the reader does not block creation.
			PartitionParentApplyResult created = applyExpectingFailure(dataSource, busyPolicy, Set.of(),
					Duration.ofMillis(500));
			assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, created.expiry().status(),
					created.expiry().message());

			AtomicReference<PartitionParentApplyResult> interrupted = new AtomicReference<>();
			try (Connection reader = dataSource.getConnection()) {
				reader.setAutoCommit(false);
				execute(reader, "SELECT count(*) FROM public.omni_busy");
				interrupted.set(applyExpectingFailure(dataSource, busyPolicy, detachOnly, Duration.ofMillis(500)));
				reader.rollback();
			}
			PartitionParentApplyResult pending = interrupted.get();
			assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, pending.expiry().status(),
					pending.expiry().message());
			assertEquals(1L, count(connection,
					"SELECT count(*) FROM pg_inherits WHERE inhrelid = 'public.omni_busy_old'::regclass AND inhdetachpending"));

			PartitionParentApplyResult finished = apply(dataSource, busyPolicy,
					Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.PARTITION_FINALIZE),
					Duration.ofMillis(500));
			assertEquals(PartitionExpiryResult.Status.APPLIED, finished.recovery().status(),
					finished.recovery().message());
			assertEquals(0L,
					count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = 'public.omni_busy_old'::regclass"));
			assertEquals(1L, count(connection, "SELECT count(*) FROM public.omni_busy_old"));
		}
	}
}
