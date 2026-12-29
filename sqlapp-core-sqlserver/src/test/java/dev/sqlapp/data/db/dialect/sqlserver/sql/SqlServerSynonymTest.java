/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Synonym;

class SqlServerSynonymTest {
	private static Synonym synonym(final String target) {
		return new Synonym("alias ] name").setSchemaName("sales.data").setObjectName(target);
	}

	private static String create(final int version, final Synonym synonym) {
		return SqlServerDialectResolver.getInstance().getDialect(version, 0).createSqlFactoryRegistry()
				.createSqlRequired(synonym, SqlType.CREATE).getFirst().getSqlText();
	}

	@Test
	void createsCatalogTargetsFrom2005ThroughLatest() {
		for (final int version : new int[] { 9, 10, 11, 13, 16 }) {
			assertEquals("CREATE SYNONYM [sales.data].[alias ]] name] FOR [remote.server].[db].[sales].[Order.Items]",
					create(version, synonym("[remote.server].[db].[sales].[Order.Items]")));
		}
		assertThrows(UnsupportedOperationException.class, () -> create(8, synonym("dbo.items")));
	}

	@Test
	void preservesEscapesOmittedSchemasAndSeparateRawNames() {
		assertTrue(create(16, synonym("[db]]name]..[item]]s]")).endsWith("FOR [db]]name]..[item]]s]"));
		assertTrue(create(16, synonym("\"db.name\".\"sche\"\"ma\".items"))
				.endsWith("FOR [db.name].[sche\"ma].[items]"));
		assertTrue(create(16, synonym("item.name").setObjectSchemaName("sales ] data"))
				.endsWith("FOR [sales ]] data].[item.name]"));
		assertTrue(create(16, synonym("items")).endsWith("FOR [items]"));
		final var reserved = new Synonym("select").setSchemaName("order").setObjectName("dbo.items");
		assertEquals("CREATE SYNONYM [order].[select] FOR [dbo].[items]", create(16, reserved));
		final var registry = SqlServerDialectResolver.getInstance().getDialect(16, 0).createSqlFactoryRegistry();
		assertEquals("DROP SYNONYM [order].[select]",
				registry.createSqlRequired(reserved, SqlType.DROP).getFirst().getSqlText());
	}

	@Test
	void rejectsMalformedTargetsAndUnsupportedLinks() {
		for (final String target : new String[] { "", " ", ".item", "db.", "a.b.c.d.e", "[unclosed",
				"[]", "[a]other", "a; DROP TABLE items", "a -- comment", "a/*comment*/", "a b" })
			assertThrows(IllegalArgumentException.class, () -> create(16, synonym(target)), target);
		assertThrows(IllegalArgumentException.class, () -> create(16, synonym(null)));
		assertThrows(IllegalArgumentException.class, () -> create(16, synonym("items").setDbLinkName("remote")));
		assertThrows(IllegalArgumentException.class, () -> create(16, synonym("items").setObjectSchemaName("")));
	}

	@Test
	void schemaDiffCreatesAndDropsSynonyms() {
		final var registry = SqlServerDialectResolver.getInstance().getDialect(16, 0).createSqlFactoryRegistry();
		final var empty = new dev.sqlapp.data.schemas.Schema("sales.data");
		final var populated = empty.clone();
		populated.getSynonyms().add(synonym("dbo.items"));
		final var added = registry.getSqlFactory(empty.diff(populated)).createDiffSql(empty.diff(populated));
		assertTrue(added.stream().anyMatch(s -> s.getSqlText().startsWith("CREATE SYNONYM")), added.toString());
		final var removed = registry.getSqlFactory(populated.diff(empty)).createDiffSql(populated.diff(empty));
		assertTrue(removed.stream().anyMatch(s -> s.getSqlText().startsWith("DROP SYNONYM")), removed.toString());
	}

	@Test
	void dropsAndReplacesOnlyChangedTargetsWithoutMutatingModels() throws Exception {
		final var registry = SqlServerDialectResolver.getInstance().getDialect(16, 0).createSqlFactoryRegistry();
		final var original = synonym("dbo.items");
		final var target = synonym("archive.items");
		final String before = original.asXml();
		final String after = target.asXml();
		final var difference = original.diff(target);
		final var sql = registry.getSqlFactory(difference).createDiffSql(difference);
		assertEquals(2, sql.size());
		assertEquals(SqlType.DROP, sql.getFirst().getSqlType());
		assertTrue(sql.getFirst().getSqlText().contains("WARNING:"));
		assertTrue(sql.getFirst().getSqlText().endsWith("DROP SYNONYM [sales.data].[alias ]] name]"));
		assertEquals(create(16, target), sql.getLast().getSqlText());
		assertEquals(before, original.asXml());
		assertEquals(after, target.asXml());
		assertEquals("DROP SYNONYM [sales.data].[alias ]] name]",
				registry.createSqlRequired(original, SqlType.DROP).getFirst().getSqlText());
		final var factory = registry.getSqlFactory(original, SqlType.ALTER);
		assertTrue(factory.createDiffSql(original.diff(original.clone())).isEmpty());
		assertThrows(IllegalArgumentException.class,
				() -> factory.createDiffSql(original.diff(target.clone().setName("renamed"))));
		assertThrows(IllegalArgumentException.class,
				() -> factory.createDiffSql(original.diff(target.clone().setSchemaName("other"))));
		assertThrows(IllegalArgumentException.class,
				() -> factory.createDiffSql(original.diff(target.clone().setCatalogName("other"))));
		assertThrows(IllegalArgumentException.class,
				() -> factory.createDiffSql(original.diff(synonym("invalid;target"))));
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(target, SqlType.ALTER));
	}
}
