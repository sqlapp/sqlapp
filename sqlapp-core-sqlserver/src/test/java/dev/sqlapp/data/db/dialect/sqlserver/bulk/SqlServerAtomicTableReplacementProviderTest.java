/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class SqlServerAtomicTableReplacementProviderTest {
	@Test void catalogColumnsStayWithinTheirVersionBoundary() {
		for (var feature:List.of(new Object[]{10,"is_tracked_by_cdc"},new Object[]{11,"is_filetable"},
				new Object[]{12,"is_memory_optimized"},new Object[]{13,"temporal_type"},
				new Object[]{13,"security_predicates"},new Object[]{14,"is_node"},new Object[]{16,"ledger_type"})) {
			int major=(Integer) feature[0]; String column=(String) feature[1];
			assertFalse(SqlServerAtomicTableReplacementProvider.catalogSql(major-1).contains(column));
			assertTrue(SqlServerAtomicTableReplacementProvider.catalogSql(major).contains(column));
		}
	}
	@Test void resolvesFrom2005AndLocksInStableOrder() {
		var resolver = DialectResolver.getInstance();
		assertThrows(IllegalArgumentException.class, () -> AtomicTableReplacementProvider.resolve(resolver.getDialect("Microsoft SQL Server", 8, 0, 0)));
		for (int major = 9; major <= 17; major++) {
			var dialect = resolver.getDialect("Microsoft SQL Server", major, 0, 0);
			var provider = AtomicTableReplacementProvider.resolve(dialect);
			assertInstanceOf(SqlServerAtomicTableReplacementProvider.class, provider);
			var a = new Table("a").setSchemaName("dbo");
			var b = new Table("b").setSchemaName("dbo");
			assertEquals(provider.lockSql(dialect, List.of(a,b)), provider.lockSql(dialect, List.of(b,a)));
			assertTrue(provider.lockSql(dialect, List.of(a)).getFirst().endsWith("WITH (TABLOCKX, HOLDLOCK)"));
			assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect,List.of(new Table("#temp").setSchemaName("dbo"))));
		}
	}
}
