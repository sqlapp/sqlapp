/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

class SqlServerRuleSqlTest {
	private static String sql(Rule rule, int version, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", version, 0, 0)
				.createSqlFactoryRegistry().createSqlRequired(rule, type).getFirst().getSqlText();
	}

	@Test
	void replaysCompleteDefinitionAndQuotesDropFrom2005() throws Exception {
		final String definition = "CREATE RULE [sales.data].[positive]]value] AS @value > 0";
		final Schema schema = new Schema("sales.data");
		schema.getRules().add(new Rule("positive]value").setDefinition(definition));
		final Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		for (int version : new int[] {9, 10, 11, 12, 13, 14, 15, 16, 17}) {
			assertEquals(definition, sql(restored.getRules().getFirst(), version, SqlType.CREATE));
			assertEquals("DROP RULE [sales.data].[positive]]value]", sql(restored.getRules().getFirst(), version, SqlType.DROP));
		}
	}

	@Test
	void refusesMissingDefinitionAndName() {
		for (String definition : new String[] {null, "", " \n\t"})
			assertThrows(IllegalArgumentException.class, () -> sql(new Rule("r").setDefinition(definition), 17, SqlType.CREATE));
		for (String name : new String[] {null, "", " "})
			assertThrows(IllegalArgumentException.class, () -> sql(new Rule(name), 17, SqlType.DROP));
	}

	@Test
	void leaves2000OnExistingPath() {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Rule("r"), SqlType.CREATE) instanceof SqlServer2005CreateRuleFactory);
		assertFalse(registry.getSqlFactory(new Rule("r"), SqlType.DROP) instanceof SqlServer2005DropRuleFactory);
	}
}
