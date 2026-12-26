/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.db.dialect.sybase.Sybase15_7;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbGenerated;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbNullability;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.DbUnique;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.WriteOptions;
import dev.sqlapp.jdbc.client.WriteResult;

/**
 * Verifies {@code getNativeUpsertStrategy()} and {@code getCountSqlSyntax()}
 * against a real SAP ASE container.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqlappJdbcSybaseTest {

	@DbTable("JC_SYBASE_ITEM")
	@DbUnique(name = "UK_JC_SYBASE_CODE", properties = "code")
	public record Item(@DbId int id, @DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String code,
			@DbColumn(length = 50) String name) {
	}

	@DbTable("JC_SYBASE_CODED")
	@DbUnique(name = "UK_JC_SYBASE_CODED_CODE", properties = "code")
	public record CodedItem(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String code,
			@DbColumn(length = 50) String name) {
	}

	private GenericContainer<?> container;
	private HikariDataSource dataSource;
	private SqlappJdbcClient client;

	@BeforeAll
	void startContainer() throws Exception {
		container = ReusableTestcontainers
				.configure(new GenericContainer<>(DockerImageName.parse("blieusong/ase-server:latest"))
						.withExposedPorts(5000)
						.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
								.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
						.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4))));
		ReusableTestcontainers.start(container);
		final String jdbcUrl = "jdbc:jtds:sybase://localhost:" + container.getMappedPort(5000) + "/master";
		waitUntilReady(jdbcUrl, "sa", "sybase");

		final HikariConfig config = new HikariConfig();
		config.setJdbcUrl(jdbcUrl);
		config.setUsername("sa");
		config.setPassword("sybase");
		config.setConnectionTestQuery("SELECT 1");
		config.setMaximumPoolSize(1);
		dataSource = new HikariDataSource(config);

		final Catalog catalog;
		try (Connection connection = dataSource.getConnection()) {
			final var metadata = connection.getMetaData();
			catalog = (Catalog) SchemaDeclaration.builder().declare(Item.class, CodedItem.class)
					.database(metadata.getDatabaseProductName(), metadata.getDatabaseMajorVersion(),
							metadata.getDatabaseMinorVersion())
					.nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		}
		client = SqlappJdbcClient.builder(dataSource).schema(catalog).register(Item.class, CodedItem.class).build();
		assertInstanceOf(Sybase15_7.class, client.dialect());

		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("IF OBJECT_ID('JC_SYBASE_ITEM') IS NOT NULL DROP TABLE JC_SYBASE_ITEM");
			statement.execute("IF OBJECT_ID('JC_SYBASE_CODED') IS NOT NULL DROP TABLE JC_SYBASE_CODED");
			for (final Table table : catalog.getSchemas().get(0).getTables()) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
	}

	private static void waitUntilReady(final String url, final String user, final String password) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofMinutes(6).toNanos();
		while (true) {
			try (Connection connection = DriverManager.getConnection(url, user, password)) {
				connection.getMetaData().getDatabaseProductVersion();
				return;
			} catch (final SQLException e) {
				if (System.nanoTime() > deadline) {
					throw e;
				}
				Thread.sleep(1000);
			}
		}
	}

	@AfterAll
	void stop() {
		if (dataSource != null) {
			dataSource.close();
		}
		if (container != null) {
			ReusableTestcontainers.stop(container);
		}
	}

	@Test
	void mergeAndBatchMergeByPrimaryKeyAndUniqueKey() {
		final WriteResult<Item> inserted = client.merge(new Item(1, "C1", "first"), WriteOptions.defaults().expectOne());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, inserted.getUpsertStrategy());
		assertEquals(1L, inserted.getKnownAffectedCount());

		final WriteResult<Item> updated = client.merge(new Item(1, "C1", "updated"),
				WriteOptions.defaults().expectOne());
		assertEquals(1L, updated.getKnownAffectedCount());

		final WriteResult<Item> batch = client.batchMerge(
				List.of(new Item(1, "C1", "batch-upd"), new Item(2, "C2", null), new Item(3, "C3", "three")),
				WriteOptions.defaults().expectOne());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, batch.getUpsertStrategy());
		assertEquals(3, batch.getEntries().size());

		final List<Item> items = client.sql("SELECT * FROM [JC_SYBASE_ITEM] WHERE [ID] < 10 ORDER BY [ID]")
				.query(Item.class).list();
		assertEquals(List.of(new Item(1, "C1", "batch-upd"), new Item(2, "C2", null), new Item(3, "C3", "three")),
				items);
		assertNull(items.get(1).name());

		client.merge(new Item(2, "IGNORED", "partial"), WriteOptions.defaults().updateColumns("name").expectOne());
		assertEquals(new Item(2, "C2", "partial"), client.find(Item.class, 2).orElseThrow());

		final WriteOptions byCode = WriteOptions.defaults().matchKey("code").expectOne();
		client.merge(new CodedItem(null, "U1", "first"), byCode);
		client.merge(new CodedItem(null, "U1", "second"), byCode);
		assertEquals("second", client.sql("SELECT [NAME] FROM [JC_SYBASE_CODED] WHERE [CODE] = 'U1'")
				.query(String.class).single());
	}

	@Test
	void countSupportsCountBigBracketIdentifiersAndNestedBlockComments() {
		client.batchMerge(List.of(new Item(11, "E1", "a"), new Item(12, "E2", "b"), new Item(13, "E3", "c")));
		assertEquals(3L,
				client.sql("SELECT [ID] FROM [JC_SYBASE_ITEM] WHERE [ID] >= 11 ORDER BY [ID]").query().count());
		assertEquals(2L, client
				.sql("SELECT /* outer /* inner ORDER BY */ */ [ID] FROM [JC_SYBASE_ITEM] WHERE [ID] >= 11 AND [ID] < 13 ORDER BY [ID]")
				.query().count());
	}
}
