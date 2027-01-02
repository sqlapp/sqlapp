/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.PublicDbLink;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

/** Column masks, scheduler jobs and remote sources. */
class SapHanaSchemaObjectSqlTest {
	private final Dialect dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0);

	@Test
	void createsTableWithMasks() {
		Table table = table();
		table.getColumns().get("CARD").setMaskingFunction("'XX' || RIGHT(CARD, 2)");
		table.getColumns().get("n 1").setMaskingFunction("'?'");
		assertTrue(create(table).endsWith("WITH MASK (CARD USING 'XX' || RIGHT(CARD, 2), \"n 1\" USING '?')"),
				create(table));
		table.getSpecifics().put("MASK_MODE", "SESSION USER");
		assertTrue(create(table).contains(" WITH SESSION USER MASK (CARD USING "), create(table));
		table.getSpecifics().put("MASK_MODE", "OTHER");
		assertThrows(IllegalArgumentException.class, () -> create(table));
	}

	@Test
	void changesOnlyTheMask() {
		Table plain = table();
		Table masked = table();
		masked.getColumns().get("CARD").setMaskingFunction("'X'");
		assertEquals("ALTER TABLE APP.T ADD MASK (CARD USING 'X')", alter(plain, masked));
		assertEquals("ALTER TABLE APP.T DROP MASK (CARD)", alter(masked, plain));
		Table other = masked.clone();
		other.getColumns().get("CARD").setMaskingFunction("'Y'");
		assertEquals("ALTER TABLE APP.T ALTER MASK (CARD USING 'Y')", alter(masked, other));
	}

	@Test
	void dropsTheMaskBeforeTheTypeChange() {
		Table masked = table();
		masked.getColumns().get("CARD").setMaskingFunction("'X'");
		Table target = table();
		target.getColumns().get("CARD").setDataType(DataType.INT).setLength((Long) null);
		assertEquals("ALTER TABLE APP.T DROP MASK (CARD); ALTER TABLE APP.T ALTER (CARD INTEGER)",
				alter(masked, target));
	}

	@Test
	void addsColumnWithMaskAndRenamesBeforeChanging() {
		Table target = table();
		target.getColumns().add("N", c -> c.setDataType(DataType.NVARCHAR).setLength(5L).setMaskingFunction("'*'"));
		assertEquals("ALTER TABLE APP.T ADD (N NVARCHAR(5)); ALTER TABLE APP.T ADD MASK (N USING '*')",
				alter(table(), target));
		Table renamed = new Table("T").setSchemaName("APP");
		renamed.setDialect(dialect);
		renamed.getColumns().add("A", c -> c.setDataType(DataType.NVARCHAR).setLength(5L));
		Table result = renamed.clone();
		result.getColumns().get("A").setMaskingFunction("'*'").setName("B");
		assertEquals("RENAME COLUMN APP.T.A TO B; ALTER TABLE APP.T ADD MASK (B USING '*')", alter(renamed, result));
	}

	@Test
	void replacesAllMasksWhenTheModeChanges() {
		Table original = table();
		original.getColumns().get("CARD").setMaskingFunction("'X'");
		Table target = original.clone();
		target.getSpecifics().put("MASK_MODE", "SESSION USER");
		target.getColumns().get("n 1").setMaskingFunction("'Y'");
		assertEquals("ALTER TABLE APP.T DROP MASK (CARD); "
				+ "ALTER TABLE APP.T ADD SESSION USER MASK (CARD USING 'X', \"n 1\" USING 'Y')",
				alter(original, target));
	}

	@Test
	void createsViewFromQuery() {
		View view = new View("V");
		view.setSchemaName("APP");
		view.setDialect(dialect);
		view.setStatement("SELECT A, B FROM T");
		assertEquals("CREATE VIEW APP.V AS SELECT A, B FROM T", create(view));
		view.getColumns().add("A");
		view.getColumns().add("b b");
		view.getSpecifics().put("IS_READ_ONLY", "TRUE");
		assertEquals("CREATE VIEW APP.V (A, \"b b\") AS SELECT A, B FROM T WITH READ ONLY", create(view));
		view.getColumns().get("b b").setMaskingFunction("'*'");
		assertEquals("CREATE VIEW APP.V (A, \"b b\") AS SELECT A, B FROM T WITH MASK (\"b b\" USING '*')",
				create(view));
		view.getSpecifics().put("HAS_STRUCTURED_PRIVILEGE_CHECK", "TRUE");
		assertThrows(IllegalArgumentException.class, () -> create(view));
		view.getColumns().get("b b").setMaskingFunction(null);
		assertTrue(create(view).endsWith(" WITH STRUCTURED PRIVILEGE CHECK"));
		view.getSpecifics().put("HAS_PARAMETERS", "TRUE");
		assertThrows(IllegalArgumentException.class, () -> create(view));
	}

	@Test
	void createsAndReplacesSchedulerJob() {
		Event job = new Event("job 1").setSchemaName("APP");
		job.setDialect(dialect);
		job.setStatement("PROCEDURE APP.P PARAMETERS X=1");
		assertThrows(IllegalArgumentException.class, () -> create(job));
		job.getSpecifics().put("CRON", "* * * * 1 0 0");
		assertEquals("CREATE SCHEDULER JOB APP.\"job 1\" CRON '* * * * 1 0 0' ENABLE PROCEDURE APP.P PARAMETERS X=1",
				create(job));
		Event changed = job.clone();
		changed.setEnabled(false);
		changed.setStarts(LocalDateTime.of(2027, 2, 1, 0, 0)).setEnds(LocalDateTime.of(2028, 1, 1, 1, 2, 3, 400));
		changed.setRemarks("it's");
		assertEquals("DROP SCHEDULER JOB APP.\"job 1\"; CREATE SCHEDULER JOB APP.\"job 1\" CRON '* * * * 1 0 0'"
				+ " FROM '2027-02-01 00:00:00.0000000' UNTIL '2028-01-01 01:02:03.0000004'"
				+ " DISABLE PROCEDURE APP.P PARAMETERS X=1; COMMENT ON SCHEDULER JOB APP.\"job 1\" IS 'it''s'",
				text(registry().createSql(job.diff(changed))));
	}

	@Test
	void createsRemoteSourceWithoutExposingMissingPassword() {
		PublicDbLink source = new PublicDbLink("rs 1");
		source.setDialect(dialect);
		assertThrows(IllegalArgumentException.class, () -> create(source));
		source.setDriverClassName("hanaodbc").setDataSource("ServerNode=h:30015;x='1'");
		String sql = "CREATE REMOTE SOURCE \"rs 1\" ADAPTER \"hanaodbc\" CONFIGURATION 'ServerNode=h:30015;x=''1'''";
		assertEquals(sql, create(source));
		source.getSpecifics().put("CREDENTIAL_TYPE", "PASSWORD");
		var error = assertThrows(IllegalArgumentException.class, () -> create(source));
		assertTrue(error.getMessage().contains("CREDENTIAL_TYPE"), error.getMessage());
		source.setUserId("U").setPassword("a;'\"b");
		assertEquals(sql + " WITH CREDENTIAL TYPE 'PASSWORD' USING 'user=\"U\";password=\"a;''\"\"b\"'", create(source));
		source.getSpecifics().put("CREDENTIAL_TYPE", "X509");
		assertThrows(IllegalArgumentException.class, () -> create(source));
		source.getSpecifics().clear();
		source.getSpecifics().put("LOCATION", "agent");
		assertThrows(IllegalArgumentException.class, () -> create(source));
		assertEquals("DROP REMOTE SOURCE \"rs 1\"", text(registry().createSql(source, SqlType.DROP)));
	}

	private Table table() {
		Table table = new Table("T").setSchemaName("APP");
		table.setDialect(dialect);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT));
		table.getColumns().add("CARD", c -> c.setDataType(DataType.NVARCHAR).setLength(20L));
		table.getColumns().add("n 1", c -> c.setDataType(DataType.NVARCHAR).setLength(20L));
		return table;
	}

	private dev.sqlapp.data.db.sql.SqlFactoryRegistry registry() {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry;
	}

	private String create(dev.sqlapp.data.schemas.DbCommonObject<?> object) {
		return text(registry().createSql(object, SqlType.CREATE));
	}

	private String alter(Table original, Table target) {
		return text(registry().createSql(
				original.diff(target, new DefaultSchemaEqualsHandler().setRenameDetection(RenameDetection.INFER)),
				SqlType.ALTER));
	}

	private static String text(List<SqlOperation> operations) {
		return operations.stream().map(op -> op.getSqlText().strip().replaceAll("\\s+", " ").replace("( ", "("))
				.collect(Collectors.joining("; "));
	}
}
