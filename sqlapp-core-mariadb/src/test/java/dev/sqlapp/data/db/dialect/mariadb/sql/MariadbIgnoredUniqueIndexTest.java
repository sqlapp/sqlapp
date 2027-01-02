/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

class MariadbIgnoredUniqueIndexTest {
	@Test
	void ignoredUniqueConstraintIsRecreatedOnce() {
		Table original = new Table("t");
		original.getColumns().add("code", c -> c.setDataType(DataType.INT));
		original.getConstraints().add(new UniqueConstraint("uq", false, original.getColumns().get("code")));
		original.getIndexes().add(new Index("uq", original.getColumns().get("code")).setUnique(true));
		Table target = original.clone();
		((UniqueConstraint) target.getConstraints().get("uq")).setVisible(false);
		target.getIndexes().get("uq").setVisible(false);
		SqlFactory<Table> factory = DialectResolver.getInstance().getDialect("MariaDB", 10, 8, 0)
				.createSqlFactoryRegistry().getSqlFactory(target, SqlType.ALTER);
		String sql = factory.createDiffSql(original.diff(target)).get(0).getSqlText();
		assertEquals(sql.indexOf("DROP INDEX"), sql.lastIndexOf("DROP INDEX"), sql);
		assertEquals(sql.indexOf("IGNORED"), sql.lastIndexOf("IGNORED"), sql);
		assertTrue(sql.contains("IGNORED"), sql);
	}
}
