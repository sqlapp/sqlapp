/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.State;

/** View replacement requires an explicit dependency-aware plan. */
public class Db2AlterViewFactory extends Db2CreateViewFactory {
	@Override
	public List<SqlOperation> createSql(dev.sqlapp.data.schemas.Table target) {
		throw new IllegalArgumentException("Db2 ALTER requires original and target models; use createDiffSql");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (difference.getState() == State.Unchanged)
			return List.of();
		if (difference.getState() == State.Added)
			return super.createSql(difference.getTarget(dev.sqlapp.data.schemas.Table.class));
		if (difference.getState() == State.Deleted) {
			dev.sqlapp.data.schemas.Table before = difference.getOriginal(dev.sqlapp.data.schemas.Table.class);
			dev.sqlapp.data.db.sql.SqlFactory<dev.sqlapp.data.schemas.Table> drop = getSqlFactoryRegistry()
					.getSqlFactory(before, dev.sqlapp.data.db.sql.SqlType.DROP);
			return drop.createSql(before);
		}
		if (difference.getState() == State.Modified && Db2AlterCommentSql.onlyRemarks(difference)) {
			dev.sqlapp.data.schemas.Table after = difference.getTarget(dev.sqlapp.data.schemas.Table.class);
			String target = "TABLE " + (getOptions().isDecorateSchemaName() && after.getSchemaName() != null
					? dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext.qualified(after.getSchemaName(),
							after.getName())
					: dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext.identifier(after.getName()));
			return List.of(createOperation(Db2AlterCommentSql.comment(getDialect(), target, after.getRemarks()),
					dev.sqlapp.data.db.sql.SqlType.SET_COMMENT, after));
		}
		if (difference.getState() == State.Modified)
			throw new IllegalArgumentException(
					"Db2 view changes require an explicit replacement plan for dependent objects and privileges");
		return super.createDiffSql(difference);
	}
}
