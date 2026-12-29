/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class PostgresDomainReferenceTest {
	@Test
	void explicitSharedDomainReferenceGeneratesQuotedTypeAndArray() {
		var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		Table table = new Table("t");
		table.getColumns().add(new Column("c").setDomain(new Domain("Email Domain").setSchemaName("Other Schema"))
				.setArrayDimension(1));
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).get(0).getSqlText();
		assertTrue(sql.contains("\"Other Schema\".\"Email Domain\"[]"), sql);
	}

	@Test
	void alterSchemaOrdersReleasingDropColumnBeforeDropDomain() {
		var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		Schema original = new Schema("s");
		original.setDialect(dialect);
		original.getDomains().add(new Domain("d").setDataType(DataType.INT));
		Table origTable = new Table("tbl");
		origTable.getColumns().add(new Column("id").setDataType(DataType.INT));
		origTable.getColumns().add(new Column("x").setDataType(DataType.DOMAIN).setDomainName("d"));
		original.getTables().add(origTable);

		Schema target = new Schema("s");
		target.setDialect(dialect);
		Table tgtTable = new Table("tbl");
		tgtTable.getColumns().add(new Column("id").setDataType(DataType.INT));
		target.getTables().add(tgtTable);

		var diff = original.diff(target);
		List<String> sqls = dialect.createSqlFactoryRegistry().getSqlFactory(diff).createDiffSql(diff).stream()
				.map(SqlOperation::getSqlText).toList();
		int alterIdx = -1;
		int dropIdx = -1;
		for (int i = 0; i < sqls.size(); i++) {
			String s = sqls.get(i).toUpperCase();
			if (s.contains("ALTER TABLE") && s.contains("DROP COLUMN")) {
				alterIdx = i;
			}
			if (s.contains("DROP DOMAIN")) {
				dropIdx = i;
			}
		}
		assertTrue(alterIdx >= 0 && dropIdx >= 0, "Expected ALTER TABLE DROP COLUMN and DROP DOMAIN: " + sqls);
		assertTrue(alterIdx < dropIdx, "ALTER TABLE DROP COLUMN must precede DROP DOMAIN: " + sqls);
	}
}
