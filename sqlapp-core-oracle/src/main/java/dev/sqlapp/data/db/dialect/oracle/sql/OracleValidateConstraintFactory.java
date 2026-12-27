package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Validate existing rows for an enabled constraint without altering the model.
 */
public class OracleValidateConstraintFactory extends AbstractSqlFactory<Constraint, OracleSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		Table table = constraint == null ? null : constraint.getAncestor(Table.class);
		if (table == null || table.getName() == null || table.getName().isBlank() || constraint.getName() == null
				|| constraint.getName().isBlank())
			throw new IllegalArgumentException(
					"VALIDATE_CONSTRAINT requires a named constraint owned by a named Schema table.");
		if (Boolean.FALSE.equals(constraint.getEnforced()) || Boolean.FALSE.equals(constraint.getEnforced()))
			throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it.");
		var builder = createSqlBuilder(getDialect());
		builder.alter().table().space().name(table, getOptions().isDecorateSchemaName()).space()
				._add("ENABLE VALIDATE CONSTRAINT").space().name(constraint, false);
		return List.of(new SqlOperation(builder.toString(), SqlType.VALIDATE_CONSTRAINT, constraint));
	}
}
