/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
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

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbNullability;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.DbUnique;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteOptions;
import dev.sqlapp.jdbc.client.WriteResult;

/**
 * Verifies {@code getNativeUpsertStrategy()} ({@code INSERT_OR_UPDATE}) and
 * {@code getCountSqlSyntax()} against the Cloud Spanner emulator container.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqlappJdbcSpannerTest {

	@DbTable("JC_SPANNER_ITEM")
	@DbUnique(name = "UK_JC_SPANNER_CODE", properties = "code")
	public record Item(@DbId long id, @DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String code,
			@DbColumn(length = 50) String name) {
	}

	private GenericContainer<?> container;
	private HikariDataSource dataSource;
	private SqlappJdbcClient client;

	@BeforeAll
	void startContainer() throws Exception {
		container = ReusableTestcontainers
				.configure(new GenericContainer<>(DockerImageName.parse("gcr.io/cloud-spanner-emulator/emulator:latest"))
						.withExposedPorts(9010)
						.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(2))));
		ReusableTestcontainers.start(container);
		final HikariConfig config = new HikariConfig();
		config.setJdbcUrl("jdbc:cloudspanner://localhost:" + container.getMappedPort(9010)
				+ "/projects/test-project/instances/test-instance/databases/jdbc-client-db"
				+ ";usePlainText=true;autoConfigEmulator=true");
		config.setMaximumPoolSize(1);
		dataSource = new HikariDataSource(config);

		final Catalog catalog;
		try (Connection connection = dataSource.getConnection()) {
			final var metadata = connection.getMetaData();
			catalog = (Catalog) SchemaDeclaration.builder().declare(Item.class)
					.database(metadata.getDatabaseProductName(), metadata.getDatabaseMajorVersion(),
							metadata.getDatabaseMinorVersion())
					.nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		}
		client = SqlappJdbcClient.builder(dataSource).schema(catalog).register(Item.class).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("DROP TABLE IF EXISTS `JC_SPANNER_ITEM`");
			for (final Table table : catalog.getSchemas().get(0).getTables()) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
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
	void insertOrUpdateByPrimaryKeyAndRefusalOfNonPkOrPartialUpdate() {
		final WriteResult<Item> inserted = client.merge(new Item(1L, "C1", "first"),
				WriteOptions.defaults().expectOne());
		assertEquals(NativeUpsertStrategy.INSERT_OR_UPDATE, inserted.getUpsertStrategy());
		assertEquals(1L, inserted.getKnownAffectedCount());

		final WriteResult<Item> updated = client.merge(new Item(1L, "C1", "updated"),
				WriteOptions.defaults().expectOne());
		assertEquals(1L, updated.getKnownAffectedCount());

		final WriteResult<Item> batch = client.batchMerge(
				List.of(new Item(1L, "C1", "batch-upd"), new Item(2L, "C2", null), new Item(3L, "C3", "three")),
				WriteOptions.defaults().expectOne());
		assertEquals(NativeUpsertStrategy.INSERT_OR_UPDATE, batch.getUpsertStrategy());
		assertEquals(3, batch.getEntries().size());

		final List<Item> items = client.sql("SELECT * FROM `JC_SPANNER_ITEM` WHERE `ID` < 10 ORDER BY `ID`")
				.query(Item.class).list();
		assertEquals(List.of(new Item(1L, "C1", "batch-upd"), new Item(2L, "C2", null), new Item(3L, "C3", "three")),
				items);
		assertNull(items.get(1).name());

		final WriteException nonPk = assertThrows(WriteException.class,
				() -> client.merge(new Item(2L, "C2", "by-code"), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, nonPk.getReason());

		final WriteException partial = assertThrows(WriteException.class,
				() -> client.merge(new Item(2L, "C2", "partial"), WriteOptions.defaults().updateColumns("name")));
		assertEquals(WriteException.Reason.UNSUPPORTED, partial.getReason());
	}

	@Test
	void countSupportsBackticksBackslashEscapesHashCommentsAndWithClause() {
		client.batchMerge(List.of(new Item(11L, "E1", "a"), new Item(12L, "E2", "b"), new Item(13L, "E3", "c")));
		assertEquals(3L,
				client.sql("SELECT `ID` FROM `JC_SPANNER_ITEM` WHERE `ID` >= 11 ORDER BY `ID`").query().count());
		assertEquals(1L, client.sql(
				"SELECT `ID` FROM `JC_SPANNER_ITEM` WHERE `CODE` = 'E1' AND `NAME` <> 'x\\' ORDER BY' # ORDER BY\nORDER BY `ID`")
				.query().count());

		final String withClause = "WITH d AS (SELECT `ID` FROM `JC_SPANNER_ITEM` WHERE `ID` >= /*min*/0)\n";
		final String main = "SELECT `ID` FROM d WHERE `ID` < /*max*/0 ORDER BY `ID`";
		for (final String sql : List.of(withClause + main, withClause + "/*%count*/\n" + main)) {
			final var query = client.sql(sql).param("min", 11L).param("max", 13L).query();
			assertEquals(2, query.list().size(), sql);
			assertEquals(2L, query.count(), sql);
		}
	}

	@DbTable("JC_SPANNER_GEN")
	public static class GenItem {
		@DbId
		public Long id;
		@DbColumn(length = 50)
		public String name;
		@dev.sqlapp.jdbc.client.DbGenerated
		@DbColumn(length = 36, defaultValue = "GENERATE_UUID()")
		public String token;

		public GenItem() {
		}

		GenItem(final Long id, final String name, final String token) {
			this.id = id;
			this.name = name;
			this.token = token;
		}
	}

	@Test
	void mergeReturnGeneratedValuesThenReturn() throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("DROP TABLE IF EXISTS `JC_SPANNER_GEN`");
			statement.execute("CREATE TABLE `JC_SPANNER_GEN` ("
					+ "`ID` INT64 NOT NULL, "
					+ "`NAME` STRING(50), "
					+ "`TOKEN` STRING(36) NOT NULL DEFAULT (GENERATE_UUID())"
					+ ") PRIMARY KEY (`ID`)");
		}
		final Catalog genCatalog = (Catalog) SchemaDeclaration.builder().declare(GenItem.class)
				.database("Google Cloud Spanner", 1, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		final SqlappJdbcClient genClient = SqlappJdbcClient.builder(dataSource).schema(genCatalog)
				.register(GenItem.class).build();
		final WriteOptions returning = WriteOptions.defaults().returnGeneratedValues().expectOne();

		final GenItem inserted = new GenItem(100L, "first", null);
		final var insResult = genClient.merge(inserted, returning);
		org.junit.jupiter.api.Assertions.assertNotNull(inserted.token);
		assertEquals(java.util.Map.of("TOKEN", inserted.token), insResult.generatedValuesOf(inserted));

		final GenItem updated = new GenItem(100L, "second", null);
		final var updResult = genClient.merge(updated, returning);
		org.junit.jupiter.api.Assertions.assertNotNull(updated.token);
		assertEquals(java.util.Map.of("TOKEN", updated.token), updResult.generatedValuesOf(updated));
	}
}
