/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;

/** Separate opt-in suite: requires CREATE/DROP TRIGGER authority. */
class Db2ITriggerExternalTest {

	@Test
	void multiEventTriggerMetadataAndCompleteDefinitionRoundTrip() throws Exception {
		try (var fixture = new Fixture()) {
			String table = fixture.name("T"), name = fixture.name("TR");
			fixture.prepareJournal();
			fixture.create("TABLE", table, "CREATE TABLE " + fixture.qualified(table) + " (ID INTEGER NOT NULL, V INTEGER)");
			fixture.journal(table);
			String ddl = "CREATE TRIGGER " + fixture.qualified(name) + " NO CASCADE BEFORE INSERT OR UPDATE ON "
					+ fixture.qualified(table) + " REFERENCING NEW AS N FOR EACH ROW MODE DB2ROW SET N.V = COALESCE(N.V,0)+1";
			fixture.create("TRIGGER", name, ddl);
			var reader = fixture.dialect.getCatalogReader().getSchemaReader().getTriggerReader();
			reader.setSchemaName(fixture.schema);
			reader.setObjectName(name);
			var triggers = reader.getAllFull(fixture.connection);
			assertEquals(1, triggers.size());
			var trigger = triggers.get(0);
			assertEquals(java.util.Set.of("INSERT", "UPDATE"), trigger.getEventManipulation());
			assertEquals(table, trigger.getTableName());
			assertEquals("N", trigger.getActionReferenceNewRow());
			assertTrue(trigger.isEnabled());
			assertFalse(trigger.getStatement().isEmpty());
			assertThrows(IllegalArgumentException.class,
					() -> fixture.dialect.createSqlFactoryRegistry().createSql(trigger, SqlType.CREATE));
			trigger.setDefinition(ddl);
			dev.sqlapp.data.schemas.Trigger restored = SchemaUtils.readXml(new StringReader(trigger.asXml()));
			fixture.drop("TRIGGER", name);
			fixture.restore("TRIGGER", name, fixture.dialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE));
			fixture.sql("INSERT INTO " + fixture.qualified(table) + " VALUES (1,NULL)");
			fixture.sql("UPDATE " + fixture.qualified(table) + " SET V=V+10 WHERE ID=1");
			try (var statement = fixture.connection.createStatement();
					var rows = statement.executeQuery("SELECT V FROM " + fixture.qualified(table))) {
				assertTrue(rows.next());
				assertEquals(12, rows.getInt(1));
			}
			assertEquals(java.util.Set.of("INSERT", "UPDATE"), reader.getAllFull(fixture.connection).get(0).getEventManipulation());
		}
	}

}
