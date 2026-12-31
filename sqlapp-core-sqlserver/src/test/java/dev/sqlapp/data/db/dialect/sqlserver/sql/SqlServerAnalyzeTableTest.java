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
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory.Sampling;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory.SamplingMode;

class SqlServerAnalyzeTableTest {
	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void generatesQuotedTableOperationAcrossVersions(int major) {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry();
		final var table = new Table("table].名").setSchemaName("schema].名");
		registry.getOptions().setDecorateSchemaName(true);
		final var operations = registry.createSqlRequired(table, SqlType.ANALYZE);
		assertEquals(1, operations.size());
		assertEquals(SqlType.ANALYZE, operations.getFirst().getSqlType());
		assertEquals("UPDATE STATISTICS [schema]].名].[table]].名]", operations.getFirst().getSqlText());
		registry.getOptions().setDecorateSchemaName(false);
		assertEquals("UPDATE STATISTICS [table]].名]",
				registry.createSqlRequired(table, SqlType.ANALYZE).getFirst().getSqlText());
	}

	@Test
	void leavesSqlServer2000Unchanged() {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Table("t"), SqlType.ANALYZE)
				instanceof SqlServerAnalyzeTableFactory);
	}

	@Test
	void rejectsMissingTableName() {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", 17, 0, 0).createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(new Table(), SqlType.ANALYZE));
	}

	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void generatesSelectedStatisticsWithEverySamplingMode(int major) throws Exception {
		final var table = new Table("t").setSchemaName("dbo");
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry();
		final var factory = (SqlServerAnalyzeTableFactory) registry.getSqlFactory(table, SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		factory.getOptions().setForceQuoteNames(true);
		final var names = new ArrayList<>(List.of("stat].名", "index;--"));
		factory.setStatisticsNames(names);
		names.clear();
		final var before = table.asXml();
		final List<Sampling> modes = List.of(Sampling.serverDefault(), Sampling.fullScan(),
				Sampling.percent(25), Sampling.rows(1234), Sampling.resample());
		final List<String> suffixes = List.of("", " WITH FULLSCAN", " WITH SAMPLE 25 PERCENT",
				" WITH SAMPLE 1234 ROWS", " WITH RESAMPLE");
		for (int i = 0; i < modes.size(); i++) {
			factory.setSampling(modes.get(i));
			final var operations = factory.createSql(table);
			assertEquals(List.of("UPDATE STATISTICS [dbo].[t] [stat]].名]" + suffixes.get(i),
					"UPDATE STATISTICS [dbo].[t] [index;--]" + suffixes.get(i)),
					operations.stream().map(op -> op.getSqlText()).toList());
			assertTrue(operations.stream().allMatch(op -> op.getSqlType() == SqlType.ANALYZE));
		}
		assertEquals(before, table.asXml());
		assertThrows(UnsupportedOperationException.class, () -> factory.getStatisticsNames().add("x"));
		factory.setStatisticsNames(List.of());
		factory.setSampling(Sampling.fullScan());
		assertEquals("UPDATE STATISTICS [dbo].[t] WITH FULLSCAN", factory.createSql(table).getFirst().getSqlText());
		factory.setSampling(Sampling.serverDefault());
		assertEquals("UPDATE STATISTICS [dbo].[t]", factory.createSql(table).getFirst().getSqlText());
	}

	@Test
	void validatesSamplingAmountsAndConflictingOptions() {
		assertThrows(IllegalArgumentException.class, () -> Sampling.percent(-1));
		assertThrows(IllegalArgumentException.class, () -> Sampling.percent(101));
		assertThrows(IllegalArgumentException.class, () -> new Sampling(SamplingMode.SAMPLE_PERCENT, null));
		assertThrows(IllegalArgumentException.class, () -> Sampling.rows(-1));
		for (var mode : List.of(SamplingMode.DEFAULT, SamplingMode.FULLSCAN, SamplingMode.RESAMPLE)) {
			assertThrows(IllegalArgumentException.class, () -> new Sampling(mode, 1L));
		}
		assertThrows(NullPointerException.class, () -> new Sampling(null, null));
		assertEquals(0L, Sampling.percent(0).amount());
		assertEquals(100L, Sampling.percent(100).amount());
		assertEquals(0L, Sampling.rows(0).amount());
		assertEquals(Long.MAX_VALUE, Sampling.rows(Long.MAX_VALUE).amount());
	}

	@Test
	void rejectsInvalidNamesAndNullConfigurationWithoutChangingPriorValues() {
		final var factory = new SqlServerAnalyzeTableFactory();
		factory.setStatisticsNames(List.of("keep"));
		assertThrows(IllegalArgumentException.class, () -> factory.setStatisticsNames(List.of(" ")));
		assertThrows(IllegalArgumentException.class, () -> factory.setStatisticsNames(List.of("x", "x")));
		assertThrows(NullPointerException.class, () -> factory.setStatisticsNames(null));
		assertThrows(NullPointerException.class, () -> factory.setStatisticsNames(java.util.Arrays.asList("x", null)));
		assertThrows(NullPointerException.class, () -> factory.setSampling(null));
		assertEquals(List.of("keep"), factory.getStatisticsNames());
		assertEquals(Sampling.serverDefault(), factory.getSampling());
	}
}
