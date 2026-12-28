/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.Set;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.SchemaProperties;

/** Comment changes do not need to replace their owning objects. */
final class Db2AlterCommentSql {
	private Db2AlterCommentSql() {
	}

	static boolean onlyRemarks(DbObjectDifference difference) {
		return Set.of(SchemaProperties.REMARKS.getLabel()).containsAll(difference.getChangedProperties().keySet());
	}

	static String comment(Dialect dialect, String target, String remarks) {
		Db2SqlBuilder builder = new Db2SqlBuilder(dialect);
		builder._add("COMMENT ON " + target + " IS ");
		// Db2 COMMENT requires a character literal; the empty literal removes it.
		builder.sqlChar(remarks == null ? "" : remarks);
		return builder.toString();
	}
}
