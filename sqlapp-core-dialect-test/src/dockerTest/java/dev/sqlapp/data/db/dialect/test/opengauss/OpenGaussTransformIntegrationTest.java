/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.test.PostgresFamilyTransformIntegrationSupport;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;

/**
 * The shared PostgreSQL-family Transform assertions on a {@code PG}
 * compatibility openGauss database. The overrides replace only what names
 * features openGauss lacks: identity columns, {@code ALTER TABLE ... ADD}
 * of a serial column, {@code lock_timeout}, {@code to_regclass}, roles without
 * a password and a transaction-outcome lookup.
 */
class OpenGaussTransformIntegrationTest extends PostgresFamilyTransformIntegrationSupport {
	private static final String WRITER_PASSWORD = "Sqlapp@2026w";
	private static final MigrationModelExecutionSettings DELETE = new MigrationModelExecutionSettings(
			Replacement.DELETE, null);
	private final OpenGaussTestDatabase database = new OpenGaussTestDatabase();

	@BeforeAll
	void start() throws Exception {
		database.start();
	}

	@AfterAll
	void stop() {
		database.stop();
	}

	@Override
	protected Connection openConnection() throws SQLException {
		return database.connect(OpenGaussTestDatabase.PG_DATABASE, "");
	}

	@Override
	protected javax.sql.DataSource dataSource() {
		var source = new org.postgresql.ds.PGSimpleDataSource();
		source.setURL(database.url(OpenGaussTestDatabase.PG_DATABASE, ""));
		source.setUser(OpenGaussTestDatabase.USER);
		source.setPassword(OpenGaussTestDatabase.PASSWORD);
		return source;
	}

	@Override
	protected String markerPrefix() {
		return "sqlapp-opengauss-transform:1";
	}

	@Override
	protected String productName() {
		return "openGauss";
	}

	private long relations(String name) throws Exception {
		return ((Number) scalar("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace"
				+ " WHERE n.nspname='" + schema + "' AND c.relname='" + name + "'")).longValue();
	}

	@Test
	@Override
	protected void refusesIncomingForeignKeysAndUnsupportedWriteEffects() throws Exception {
		var model = declared();
		// openGauss has no identity columns and cannot add a serial column; an owned
		// sequence and a stored generated column stand in for them.
		for (String feature : List.of("CREATE TABLE %s.child (id int REFERENCES %s (id))",
				"ALTER TABLE %2$s ADD COLUMN parent int REFERENCES %2$s (id)",
				"CREATE FUNCTION %1$s.noop() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';"
						+ " CREATE TRIGGER t BEFORE INSERT ON %2$s FOR EACH ROW EXECUTE PROCEDURE %1$s.noop()",
				"ALTER TABLE %2$s ENABLE ROW LEVEL SECURITY",
				"CREATE ROW LEVEL SECURITY POLICY p ON %2$s USING (true)",
				"CREATE TABLE %1$s.inherited () INHERITS (%2$s)", "CREATE SEQUENCE %1$s.owned OWNED BY %2$s.id",
				"ALTER TABLE %2$s ADD COLUMN doubled int GENERATED ALWAYS AS (id * 2) STORED")) {
			begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
			connection.commit();
			try {
				sql(feature.formatted(schema, relation()));
			} catch (java.sql.SQLException unsupported) {
				// openGauss 5.0 cannot create INHERITS children; 7.0 can.
				assertTrue(feature.contains("INHERITS") && unsupported.getMessage().contains("INHERITS"),
						unsupported.getMessage());
				connection.rollback();
				sql("DROP SCHEMA " + schema + " CASCADE");
				connection.commit();
				continue;
			}
			var refused = assertThrows(IllegalArgumentException.class, () -> begin(model), feature);
			assertTrue(refused.getMessage().contains("nothing was changed"), refused.getMessage());
			assertEquals("a", scalar("SELECT value FROM " + relation()));
			connection.rollback();
			sql("DROP SCHEMA " + schema + " CASCADE");
			connection.commit();
		}
		// A partitioned table with the model's name is refused as well.
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + relation() + " (id int, value varchar(10)) PARTITION BY RANGE (id)"
				+ " (PARTITION p1 VALUES LESS THAN (MAXVALUE))");
		sql("COMMENT ON TABLE " + relation() + " IS 'sqlapp-opengauss-transform:1 model=Order schema=" + schema
				+ " relation=Order'");
		var partitioned = assertThrows(IllegalArgumentException.class, () -> begin(model));
		assertTrue(partitioned.getMessage().contains("inheritance or partitions"), partitioned.getMessage());
		connection.rollback();
		// A foreign key from the output to another table is allowed.
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".parent (id int PRIMARY KEY)");
		sql("INSERT INTO " + schema + ".parent VALUES (1), (2)");
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		sql("ALTER TABLE " + relation() + " ADD FOREIGN KEY (id) REFERENCES " + schema + ".parent");
		begin(model).materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
		assertEquals(2, scalar("SELECT id FROM " + relation()));
	}

	@Test
	@Override
	protected void nonOwnerReusesOutputsWithDataPrivilegesOnly() throws Exception {
		var model = incremental();
		var view = model("Report", MigrationModel.Materialization.VIEW, List.of(), List.of());
		begin(model, view).materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'a' AS value", false,
				"lineage");
		// openGauss roles need a password, also to SET ROLE.
		sql("CREATE ROLE sqlapp_model_writer PASSWORD '" + WRITER_PASSWORD + "'");
		sql("GRANT USAGE ON SCHEMA " + schema + " TO sqlapp_model_writer");
		sql("GRANT SELECT, INSERT, UPDATE, DELETE ON " + relation() + " TO sqlapp_model_writer");
		begin(view).materialize(connection, view, "SELECT 1 AS id");
		commit();
		var writer = open();
		try (var statement = writer.createStatement()) {
			statement.execute("SET ROLE sqlapp_model_writer PASSWORD '" + WRITER_PASSWORD + "'");
		}
		begin(writer, DELETE, model).materializeIncremental(writer, model, "SELECT 1 AS id, 1 AS part, 'b' AS value",
				true, "lineage");
		begin(writer, DELETE, model).materializeIncremental(writer, model, "SELECT 2 AS id, 1 AS part, 'c' AS value",
				false, "lineage");
		assertEquals("c", scalar(writer, "SELECT value FROM " + relation()));
		var truncate = assertThrows(IllegalArgumentException.class,
				() -> begin(writer, MigrationModelExecutionSettings.DEFAULT, model).materializeIncremental(writer,
						model, "SELECT 3 AS id, 1 AS part, 'd' AS value", false, "lineage"));
		assertTrue(truncate.getMessage().contains("DELETE replacement"));
		var lineage = assertThrows(IllegalArgumentException.class, () -> begin(writer, DELETE, model)
				.materializeIncremental(writer, model, "SELECT 3 AS id, 1 AS part, 'd' AS value", false, "changed"));
		assertTrue(lineage.getMessage().contains("owner"));
		assertThrows(IllegalArgumentException.class,
				() -> begin(writer, DELETE, view).materialize(writer, view, "SELECT 2 AS id"));
		assertEquals("c", scalar(writer, "SELECT value FROM " + relation()));
		writer.rollback();
	}

	@Test
	@Override
	protected void outputLocksExcludeRunsAcrossConnectionsAndSchemaSpellings() throws Exception {
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		commit();
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
		var other = open();
		try (var statement = other.createStatement()) {
			statement.execute("SET search_path TO " + schema);
		}
		var unqualified = new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				model.columns(), model.primaryKey());
		var quick = new MigrationModelExecutionSettings(Replacement.TRUNCATE, Duration.ofMillis(200));
		long started = System.nanoTime();
		var locked = assertThrows(IllegalStateException.class, () -> begin(other, quick, unqualified));
		assertTrue(locked.getMessage().contains("Another sqlapp Transform run"), locked.getMessage());
		assertTrue(locked.getMessage().contains("lock timeout of 200ms"), locked.getMessage());
		assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 3000);
		other.rollback();
		var different = model("Other", MigrationModel.Materialization.TABLE, List.of(), List.of());
		begin(other, quick, different);
		other.rollback();
		// TRUNCATE holds its lock until the run ends: readers wait and time out.
		try (var statement = other.createStatement()) {
			statement.execute("SET lockwait_timeout = 200");
			assertThrows(SQLException.class, () -> statement.executeQuery("SELECT count(*) FROM " + relation()));
		}
		other.rollback();
		connection.rollback();
		// With DELETE, snapshot readers keep seeing the committed rows.
		begin(connection, DELETE, model).materialize(connection, model, "SELECT 3 AS id, 'c'::text AS value");
		assertEquals("a", scalar(other, "SELECT value FROM " + relation()));
		connection.commit();
		other.commit();
		assertEquals("c", scalar(other, "SELECT value FROM " + relation()));
	}

	@Test
	@Override
	protected void defaultLockTimeoutIsThreeSecondsAndReportedInEvidence() throws Exception {
		var model = declared();
		var executor = begin(model);
		assertEquals("3s", scalar("SHOW lockwait_timeout"));
		var evidence = executor.transactionEvidence(connection);
		assertEquals(productName(), evidence.product());
		assertEquals(3000L, evidence.lockTimeoutMillis());
		assertEquals(Replacement.TRUNCATE, evidence.replacement());
		assertEquals("bigint", evidence.transactionIdType());
		assertTrue(evidence.transactionId().matches("\\d+"), evidence.transactionId());
		assertTrue(evidence.serverVersion().contains("openGauss"), evidence.serverVersion());
		// No server function reports the outcome of a past transaction.
		assertNull(evidence.statusQuery());
		assertThrows(UnsupportedOperationException.class, () -> executor.transactionStatus(connection, evidence));
		executor.materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		connection.commit();
		// The setting is transaction-local.
		assertNotEquals("3s", scalar("SHOW lockwait_timeout"));
	}

	@Test
	@Override
	protected void laterFailureRollsBackOutputsAndNewMarkers() throws Exception {
		var first = declared();
		var second = model("Second", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var executor = begin(first, second);
		executor.materialize(connection, first, "SELECT 1 AS id, 'a'::text AS value");
		assertThrows(SQLException.class, () -> executor.materialize(connection, second, "SELECT 1/0 AS id"));
		connection.rollback();
		assertEquals(0L, relations("Order"));
		noStage();
	}

	@Test
	void refusesStructuralRebuildsAndTreeSteps() throws Exception {
		var model = declared();
		var rebuild = new MigrationModelExecutionSettings(Replacement.DELETE, null, true);
		var refused = assertThrows(IllegalArgumentException.class, () -> begin(connection, rebuild, model));
		assertTrue(refused.getMessage().contains("not supported on openGauss"), refused.getMessage());
		assertFalse(dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection).supportsTreeSteps());
	}
}
