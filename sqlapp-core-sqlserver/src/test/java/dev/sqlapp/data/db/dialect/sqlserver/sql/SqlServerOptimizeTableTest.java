/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SqlServerOptimizeTableTest {
	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void reorganizesAllIndexesWithQuotedIdentity(int major) throws Exception {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry();
		final var table = new Table("table].名").setSchemaName("schema].名");
		final var before = table.asXml();
		registry.getOptions().setForceQuoteNames(false);
		registry.getOptions().setDecorateSchemaName(true);
		final var operations = registry.createSqlRequired(table, SqlType.OPTIMIZE);
		assertEquals(1, operations.size());
		assertEquals(SqlType.OPTIMIZE, operations.getFirst().getSqlType());
		assertEquals("ALTER INDEX ALL ON [schema]].名].[table]].名] REORGANIZE", operations.getFirst().getSqlText());
		registry.getOptions().setDecorateSchemaName(false);
		assertEquals("ALTER INDEX ALL ON [table]].名] REORGANIZE",
				registry.createSqlRequired(table, SqlType.OPTIMIZE).getFirst().getSqlText());
		assertEquals(before, table.asXml());
	}

	@Test
	void selectsRawIndexNamesAndLobCompactionWithoutMutatingCallerState() throws Exception {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 17, 0, 0)
				.createSqlFactoryRegistry();
		final var table = new Table("t").setSchemaName("dbo");
		final var factory = (SqlServerOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
		final var names = new ArrayList<>(List.of("ALL", "ix];--"));
		factory.setIndexNames(names);
		names.clear();
		assertThrows(UnsupportedOperationException.class, () -> factory.getIndexNames().add("other"));
		assertNull(factory.getLobCompaction());
		for (Boolean option : new Boolean[] {null, false, true}) {
			factory.setLobCompaction(option);
			String suffix = option == null ? "" : " WITH (LOB_COMPACTION = " + (option ? "ON" : "OFF") + ")";
			assertEquals(List.of("ALTER INDEX [ALL] ON [dbo].[t] REORGANIZE" + suffix,
					"ALTER INDEX [ix]];--] ON [dbo].[t] REORGANIZE" + suffix),
					factory.createSql(table).stream().map(op -> op.getSqlText()).toList());
		}
		factory.setIndexNames(List.of());
		assertEquals("ALTER INDEX ALL ON [dbo].[t] REORGANIZE WITH (LOB_COMPACTION = ON)",
				factory.createSql(table).getFirst().getSqlText());
	}

	@Test
	void rejectsInvalidSelectionAndMissingTableWithoutLosingPriorSelection() {
		final var factory = new SqlServerOptimizeTableFactory();
		factory.setIndexNames(List.of("keep"));
		for (List<String> names : List.of(List.of(""), List.of(" "), List.of("a", "a")))
			assertThrows(IllegalArgumentException.class, () -> factory.setIndexNames(names));
		assertThrows(NullPointerException.class, () -> factory.setIndexNames(null));
		assertThrows(NullPointerException.class, () -> factory.setIndexNames(java.util.Arrays.asList("a", null)));
		assertEquals(List.of("keep"), factory.getIndexNames());
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 17, 0, 0)
				.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(new Table(), SqlType.OPTIMIZE));
	}

	@Test
	void leaves2000Unchanged() {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0)
				.createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Table("t"), SqlType.OPTIMIZE) instanceof SqlServerOptimizeTableFactory);
	}
}
