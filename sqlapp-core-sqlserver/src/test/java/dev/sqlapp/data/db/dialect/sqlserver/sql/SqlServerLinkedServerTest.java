/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.AzureSqlDatabase;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PublicDbLink;

class SqlServerLinkedServerTest {
	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void quotesRawNameAndPreservesMappingsByDefault(int major) {
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry();
		var link = new PublicDbLink("server';--].名");
		var factory = (SqlServer2005DropPublicDbLinkFactory) registry.getSqlFactory(link, SqlType.DROP);
		assertFalse(factory.isDropLogins());
		String wrapped = factory.createSql(link).getFirst().getSqlText();
		assertTrue(wrapped.startsWith("EXEC (N'"));
		String sql = wrapped.replace("''", "'");
		assertTrue(sql.contains("server_id > 0 AND is_linked=1 AND name=N'server'';--].名'"));
		assertTrue(sql.contains("@server=N'server'';--].名'"));
		assertTrue(sql.contains("@sqlapp_dropserver_result <> 0 RAISERROR"));
		assertFalse(sql.contains("@droplogins"));
		factory.setDropLogins(true);
		assertTrue(factory.createSql(link).getFirst().getSqlText().replace("''", "'").contains("@droplogins='droplogins'"));
	}

	@Test
	void refusesLocalRemoteAndInvalidNamesAndDoesNotEnableAzureDatabase() {
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 17, 0, 0).createSqlFactoryRegistry();
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(new PublicDbLink("link"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(new PublicDbLink("local").setId("0"), SqlType.DROP));
		for (String kind : List.of("false", "0", "unknown")) {
			var link = new PublicDbLink("remote"); link.getSpecifics().put("is_linked", kind);
			assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(link, SqlType.DROP));
		}
		for (String name : new String[] {null, "", " ", "a\0b", "x".repeat(129)})
			assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(new PublicDbLink(name), SqlType.DROP));
		assertThrows(UnsupportedOperationException.class,
				() -> new AzureSqlDatabase().createSqlFactoryRegistry().createSqlRequired(new PublicDbLink("link"), SqlType.DROP));
		var old = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(old.getSqlFactory(new PublicDbLink("link"), SqlType.DROP) instanceof SqlServer2005DropPublicDbLinkFactory);
	}
}
