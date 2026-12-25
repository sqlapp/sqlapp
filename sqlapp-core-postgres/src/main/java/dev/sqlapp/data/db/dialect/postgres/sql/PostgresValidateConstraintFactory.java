package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;

/**
 * Validate an existing constraint without changing its definition or
 * enforcement state.
 */
public class PostgresValidateConstraintFactory extends AbstractSqlFactory<Constraint, PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		if (constraint == null || constraint.getAncestor(dev.sqlapp.data.schemas.Table.class) == null
				|| constraint.getTableName() == null || constraint.getTableName().isBlank()
				|| constraint.getName() == null || constraint.getName().isBlank())
			throw new IllegalArgumentException(
					"VALIDATE_CONSTRAINT requires a named constraint owned by a named Schema table.");
		if (Boolean.FALSE.equals(constraint.getEnforced()) || Boolean
				.parseBoolean(constraint.getSpecifics().get(Postgres180CreateCheckConstraintFactory.NOT_ENFORCED)))
			throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it.");
		var builder = createSqlBuilder(getDialect());
		builder.alter().table().space()
				.name(constraint.getAncestor(dev.sqlapp.data.schemas.Table.class), getOptions().isDecorateSchemaName())
				.space()._add("VALIDATE CONSTRAINT").space().name(constraint, false);
		return List.of(new SqlOperation(builder.toString(), SqlType.VALIDATE_CONSTRAINT, constraint));
	}
}
