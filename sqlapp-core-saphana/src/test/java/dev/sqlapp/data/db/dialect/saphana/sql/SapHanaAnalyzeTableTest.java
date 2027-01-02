/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.saphana.SapHana;
import dev.sqlapp.data.db.dialect.saphana.SapHanaCloud;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SapHanaAnalyzeTableTest {
	@Test
	void refreshesTheStatisticsOfTheTable() throws Exception {
		for (var resolved : List.of(DialectResolver.getInstance().getDialect("HDB", 2, 0, 0),
				DialectResolver.getInstance().getDialect("HDB", 4, 0, 0))) {
			assertInstanceOf(SapHana.class, resolved);
			var factory = (SapHanaAnalyzeTableFactory) resolved.createSqlFactoryRegistry()
					.getSqlFactory(new Table("t"), SqlType.ANALYZE);
			factory.getOptions().setDecorateSchemaName(true);
			var table = new Table("t \"名").setSchemaName("My Schema");
			var before = table.asXml();
			var operation = factory.createSql(table).getFirst();
			assertEquals("REFRESH STATISTICS ON \"My Schema\".\"t \"\"名\"", operation.getSqlText());
			assertEquals(SqlType.ANALYZE, operation.getSqlType());
			factory.getOptions().setDecorateSchemaName(false);
			assertEquals("REFRESH STATISTICS ON \"t \"\"名\"", factory.createSql(table).getFirst().getSqlText());
			assertEquals(before, table.asXml());
			assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table()));
		}
		assertInstanceOf(SapHanaCloud.class,
				DialectResolver.getInstance().getDialect("HDB", 4, 0, 0));
	}
}
