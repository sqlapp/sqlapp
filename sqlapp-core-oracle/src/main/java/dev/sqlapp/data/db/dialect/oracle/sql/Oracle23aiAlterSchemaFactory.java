/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Schema;

/**
 * Removes domains after table detachments and other dependent-object changes.
 */
public class Oracle23aiAlterSchemaFactory extends OracleAlterSchemaFactory {
	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var operations = super.createDiffSql(difference);
		OracleDomainDependencies.validateRemovals(List.of(difference.getTarget(Schema.class)), operations);
		return OracleDomainDependencies.postponeDrops(operations);
	}
}
