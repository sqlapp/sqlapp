/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.saphana.sql.SapHanaCreateStatisticsFactory.RefreshType;
import dev.sqlapp.data.db.dialect.saphana.sql.SapHanaCreateStatisticsFactory.StatisticsType;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Table;

class SapHanaCreateStatisticsTest {
	@Test
	void createsStatisticsWithServerDefaultsAndOptions() throws Exception {
		for (int major : new int[] { 2, 4 }) {
			var factory = factory(major);
			var table = new Table("t \"名").setSchemaName("My Schema");
			var before = table.asXml();
			factory.getOptions().setDecorateSchemaName(false);
			assertEquals("CREATE STATISTICS ON \"t \"\"名\"", factory.createSql(table).getFirst().getSqlText());
			factory.getOptions().setDecorateSchemaName(true);
			var operations = factory.createSql(table);
			assertEquals(1, operations.size());
			assertEquals("CREATE STATISTICS ON \"My Schema\".\"t \"\"名\"", operations.getFirst().getSqlText());
			assertEquals(SqlType.CREATE_STATISTICS, operations.getFirst().getSqlType());

			factory.setColumnNames(List.of("a b", "c\"d"));
			factory.setStatisticsType(StatisticsType.SIMPLE);
			factory.setRefreshType(RefreshType.MANUAL);
			assertEquals("CREATE STATISTICS ON \"My Schema\".\"t \"\"名\" ( \"a b\", \"c\"\"d\" ) TYPE SIMPLE REFRESH TYPE MANUAL",
					factory.createSql(table).getFirst().getSqlText());
			assertEquals(before, table.asXml());
		}
	}

	@Test
	void rejectsMissingNames() {
		var factory = factory(2);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
		assertThrows(IllegalArgumentException.class, () -> factory.setColumnNames(List.of(" ")));
		assertThrows(IllegalArgumentException.class, () -> factory.setColumnNames(Arrays.asList("a", null)));
	}

	@Test
	void doesNotReplaceTableCreationInSchemaDifferences() {
		var registry = DialectResolver.getInstance().getDialect("HDB", 2, 0, 0).createSqlFactoryRegistry();
		assertInstanceOf(SapHanaCreateTableFactory.class, registry.getSqlFactory(new Table("t"), State.Added));
	}

	private static SapHanaCreateStatisticsFactory factory(int major) {
		return (SapHanaCreateStatisticsFactory) DialectResolver.getInstance().getDialect("HDB", major, 0, 0)
				.createSqlFactoryRegistry().getSqlFactory(new Table("t"), SqlType.CREATE_STATISTICS);
	}
}
