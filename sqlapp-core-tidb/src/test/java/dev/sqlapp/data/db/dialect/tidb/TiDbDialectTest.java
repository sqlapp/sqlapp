/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.sql.DatabaseMetaData;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySql801;
import dev.sqlapp.data.db.dialect.mysql.MySql8019;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.tidb.metadata.TiDbCatalogReader;
import dev.sqlapp.data.db.dialect.tidb.resolver.TiDbDialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class TiDbDialectTest {
	private final Dialect dialect = new TiDb75();

	/** Metadata that fails on any call other than the identity getters. */
	private static DatabaseMetaData metadata(final String product, final String version, final int major,
			final int minor) {
		return (DatabaseMetaData) Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> switch (m.getName()) {
				case "getDatabaseProductName" -> product;
				case "getDatabaseProductVersion" -> version;
				case "getDatabaseMajorVersion" -> major;
				case "getDatabaseMinorVersion" -> minor;
				default -> throw new AssertionError("Unexpected metadata call: " + m.getName());
				});
	}

	private List<String> sql(final Object object, final SqlType type) {
		final List<SqlOperation> operations = dialect.createSqlFactoryRegistry().createSql(object, type);
		return operations.stream().map(SqlOperation::getSqlText).collect(Collectors.toList());
	}

	private static Table table() {
		final Table table = new Table("orders");
		table.getColumns().add("id", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add("code", c -> c.setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("PRIMARY", table.getColumns().get("id"));
		return table;
	}

	@Test
	void identifiesTiDbFromTheServerVersionWithoutQuery() {
		final var resolver = new TiDbDialectResolver();
		assertInstanceOf(TiDb76.class,
				resolver.resolveDatabaseMetaData(metadata("MySQL", "8.0.11-TiDB-v8.5.4", 8, 0)));
		assertInstanceOf(TiDb76.class,
				resolver.resolveDatabaseMetaData(metadata("MySQL", "8.0.11-TiDB-v7.6.0", 8, 0)));
		assertEquals(TiDb75.class,
				resolver.resolveDatabaseMetaData(metadata("MySQL", "8.0.11-TiDB-v7.5.6", 8, 0)).getClass(),
				"TiDB 7.5 has no TIDB_CHECK_CONSTRAINTS");
		assertNull(resolver.resolveDatabaseMetaData(metadata("MySQL", "8.4.5", 8, 4)), "Plain MySQL");
		assertNull(resolver.resolveDatabaseMetaData(metadata("MariaDB", "11.4.5-MariaDB", 11, 4)));
		final var old = assertThrows(IllegalStateException.class,
				() -> resolver.resolveDatabaseMetaData(metadata("MySQL", "5.7.25-TiDB-v6.5.0", 5, 7)));
		assertTrue(old.getMessage().contains("6.5") || old.getCause().getMessage().contains("6.5"),
				old.getMessage());
		assertThrows(IllegalStateException.class,
				() -> resolver.resolveDatabaseMetaData(metadata("MySQL", "8.0.11-TiDB-v9.0.0", 8, 0)));
	}

	@Test
	void resolvesOfflineByTiDbReleaseAndAppliesTinyIntMapping() {
		final Dialect offline = DialectResolver.getInstance().getDialect("TiDB", 8, 5, null);
		assertInstanceOf(TiDb76.class, offline);
		assertInstanceOf(MySql801.class, offline);
		assertFalse(offline instanceof MySql8019, "TiDB has no INSERT ... AS alias row alias");
		assertEquals("TiDB", offline.getProductName());
		assertThrows(IllegalArgumentException.class,
				() -> DialectResolver.getInstance().getDialect("TiDB", 6, 5, null), "Before TiDB 7.5");
		final Dialect numeric = DialectResolver.getInstance().getDialect("TiDB", 7, 5, null,
				Map.of("mysql.tinyInt1Mapping", "numeric"));
		assertEquals(MySqlTinyInt1Mapping.NUMERIC, ((TiDb75) numeric).getTinyInt1Mapping());
		assertEquals(TiDb75.class, numeric.getClass(), "The mapping keeps the TiDB release");
		final Dialect numeric8 = DialectResolver.getInstance().getDialect("TiDB", 8, 5, null,
				Map.of("mysql.tinyInt1Mapping", "numeric"));
		assertInstanceOf(TiDb76.class, numeric8);
		assertEquals(MySqlTinyInt1Mapping.NUMERIC, ((TiDb75) numeric8).getTinyInt1Mapping());
		assertFalse(DialectResolver.getInstance().getDialect("MySQL", 8, 0, 11) instanceof TiDB);
	}

	@Test
	void generatesClusteringAutoRandomAndShardBits() {
		final Table table = table();
		table.getConstraints().getPrimaryKeyConstraint().getSpecifics().put(TiDB.CLUSTERED, "clustered");
		table.getColumns().get("id").getSpecifics().put(TiDB.AUTO_RANDOM, "5,54");
		final String create = String.join("\n", sql(table, SqlType.CREATE));
		assertTrue(create.matches("(?s).*PRIMARY KEY\\s*\\(\\s*`?id`?\\s*\\)\\s*CLUSTERED.*"), create);
		assertTrue(create.contains("AUTO_RANDOM(5, 54)"), create);

		final Table sharded = table().setName("events");
		sharded.getConstraints().getPrimaryKeyConstraint().getSpecifics().put(TiDB.CLUSTERED, "NONCLUSTERED");
		sharded.getSpecifics().put(TiDB.SHARD_ROW_ID_BITS, "4");
		final String shardedCreate = String.join("\n", sql(sharded, SqlType.CREATE));
		assertTrue(shardedCreate.contains("NONCLUSTERED"), shardedCreate);
		assertTrue(shardedCreate.matches("(?s).*SHARD_ROW_ID_BITS\\s*=\\s*4.*"), shardedCreate);
	}

	@Test
	void rejectsInvalidTiDbSpecifics() {
		final Table table = table();
		table.getConstraints().getPrimaryKeyConstraint().getSpecifics().put(TiDB.CLUSTERED, "maybe");
		assertThrows(IllegalArgumentException.class, () -> sql(table, SqlType.CREATE));
		final Table random = table();
		random.getColumns().get("code").getSpecifics().put(TiDB.AUTO_RANDOM, "5");
		assertThrows(IllegalArgumentException.class, () -> sql(random, SqlType.CREATE), "Not BIGINT");
	}

	@Test
	void rejectsDefinitionsTiDbWouldIgnoreOrNotAccept() {
		final Table desc = table();
		desc.getIndexes().add(new Index("ix_code"));
		desc.getIndexes().get("ix_code").getColumns().add(desc.getColumns().get("code"), Order.Desc);
		var failure = assertThrows(IllegalArgumentException.class, () -> sql(desc, SqlType.CREATE));
		assertTrue(failure.getMessage().contains("DESC"), failure.getMessage());

		for (final IndexType type : List.of(IndexType.FullText, IndexType.Hash)) {
			final Table typed = table();
			final Index index = new Index("ix_code");
			index.setIndexType(type);
			typed.getIndexes().add(index);
			index.getColumns().add(typed.getColumns().get("code"));
			failure = assertThrows(IllegalArgumentException.class, () -> sql(typed, SqlType.CREATE));
			assertTrue(failure.getMessage().contains("TiDB"), failure.getMessage());
		}

		final Table invisible = table();
		invisible.getColumns().get("code").setHidden(true);
		assertThrows(IllegalArgumentException.class, () -> sql(invisible, SqlType.CREATE));

		final Table spatial = table();
		spatial.getColumns().add("location", c -> c.setDataType(DataType.GEOMETRY));
		assertThrows(IllegalArgumentException.class, () -> sql(spatial, SqlType.CREATE));
	}

	@Test
	void failsForStoredProgramsInsteadOfProducingNoSql() {
		final var function = new Function("f");
		function.setStatement("RETURN 1");
		assertThrows(UnsupportedOperationException.class, () -> sql(function, SqlType.CREATE));
		final var procedure = new Procedure("p");
		procedure.setStatement("BEGIN END");
		assertThrows(UnsupportedOperationException.class, () -> sql(procedure, SqlType.CREATE));
		final var trigger = new Trigger("t");
		trigger.setStatement("SET NEW.a = 1");
		assertThrows(UnsupportedOperationException.class, () -> sql(trigger, SqlType.CREATE));
	}

	@Test
	void generatesTiDbSequenceSyntax() {
		final Sequence sequence = new Sequence("s");
		sequence.setStartValue(BigInteger.TEN);
		sequence.setIncrementBy(BigInteger.valueOf(5));
		sequence.setMinValue(BigInteger.ONE);
		sequence.setMaxValue(BigInteger.valueOf(1000));
		sequence.setCacheSize(0);
		sequence.setCycle(true);
		final String create = String.join("\n", sql(sequence, SqlType.CREATE));
		assertTrue(create.startsWith("CREATE SEQUENCE"), create);
		assertTrue(create.contains("START WITH 10"), create);
		assertTrue(create.contains("NOCACHE") && create.contains("CYCLE"), create);
		assertEquals("NEXT VALUE FOR s", dialect.getSequenceNextValString("s"));

		sequence.setNextValue(BigInteger.valueOf(500));
		final String restarted = String.join("\n", sql(sequence, SqlType.CREATE));
		assertTrue(restarted.contains("RESTART WITH 500"), restarted);

		final Sequence typed = new Sequence("t");
		typed.setDataType(DataType.INT);
		assertThrows(IllegalArgumentException.class, () -> sql(typed, SqlType.CREATE));
	}

	@Test
	void transformProviderRejectsOtherProductsAndDerivedProductNames() {
		var provider = new dev.sqlapp.data.db.dialect.tidb.model.TiDbMigrationModelExecutorProvider();
		assertTrue(provider.supports(new TiDb75()));
		assertTrue(provider.supports(new TiDb76()));
		assertFalse(provider.supports(DialectResolver.getInstance().getDialect("MySQL", 8, 4, null)));
		assertFalse(provider.supports(new TiDb76() {
			@Override
			public String getProductName() { return "Another product"; }
		}));
	}

	@Test
	void registersTiDbMaintenanceReadersAndBulk() {
		assertInstanceOf(dev.sqlapp.data.db.dialect.tidb.partition.TiDbPartitionDdlFactory.class, dialect.createPartitionDdlFactory());
		assertInstanceOf(dev.sqlapp.data.db.dialect.tidb.purge.TiDbRowPurgeSupport.class, dialect.createRowPurgeSupport());
		assertInstanceOf(dev.sqlapp.data.db.dialect.tidb.partition.TiDbPartitionApplySupport.class, dialect.createMaintenanceSessionSupport());
		assertInstanceOf(TiDbCatalogReader.class, dialect.getCatalogReader());
		assertFalse(dialect.supportedSchemaTypes().contains(Function.class));
		assertFalse(dialect.supportedSchemaTypes().contains(Trigger.class));
		assertTrue(dialect.supportedSchemaTypes().contains(Sequence.class));
		assertNotNull(BulkInsertResolver.resolve(dialect));
		assertNotNull(BulkUpsertResolver.resolve(dialect));
	}
}
