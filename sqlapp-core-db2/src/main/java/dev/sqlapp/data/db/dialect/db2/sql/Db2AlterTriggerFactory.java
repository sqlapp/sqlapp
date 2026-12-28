/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.State;

public class Db2AlterTriggerFactory extends Db2CreateTriggerFactory {
	@Override
	public List<SqlOperation> createSql(dev.sqlapp.data.schemas.Trigger target) {
		throw new IllegalArgumentException("Db2 ALTER requires original and target models; use createDiffSql");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (difference.getState() == State.Unchanged)
			return List.of();
		if (difference.getState() == State.Added)
			return super.createSql(difference.getTarget(dev.sqlapp.data.schemas.Trigger.class));
		if (difference.getState() == State.Deleted) {
			dev.sqlapp.data.schemas.Trigger before = difference.getOriginal(dev.sqlapp.data.schemas.Trigger.class);
			dev.sqlapp.data.db.sql.SqlFactory<dev.sqlapp.data.schemas.Trigger> drop = getSqlFactoryRegistry()
					.getSqlFactory(before, dev.sqlapp.data.db.sql.SqlType.DROP);
			return drop.createSql(before);
		}
		if (difference.getState() == State.Modified && Db2AlterCommentSql.onlyRemarks(difference)) {
			dev.sqlapp.data.schemas.Trigger after = difference.getTarget(dev.sqlapp.data.schemas.Trigger.class);
			String target = "TRIGGER " + Db2CreateTriggerFactory.name(after, getOptions().isDecorateSchemaName());
			return List.of(createOperation(Db2AlterCommentSql.comment(getDialect(), target, after.getRemarks()),
					dev.sqlapp.data.db.sql.SqlType.SET_COMMENT, after));
		}
		if (difference.getState() == State.Modified)
			throw new IllegalArgumentException(
					"Db2 trigger changes require an explicit replacement plan preserving trigger activation order");
		return super.createDiffSql(difference);
	}
}
