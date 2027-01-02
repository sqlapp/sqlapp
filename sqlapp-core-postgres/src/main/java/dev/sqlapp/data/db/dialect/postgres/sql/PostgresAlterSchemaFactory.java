/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.sql.AlterSchemaFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Schema;

/** Composes shared schema changes with PostgreSQL-only object changes. */
public class PostgresAlterSchemaFactory extends AlterSchemaFactory {
	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		return createDiffSql(difference, Map.of());
	}

	/** External secret values use the same object-id keys as CREATE. */
	public List<SqlOperation> createDiffSql(DbObjectDifference difference, Map<String, String> externalValues) {
		var partitions = PostgresPartitionChanges.resolve(difference,
				PostgresPartitionChanges.find((Schema) difference.getOriginal(), (Schema) difference.getTarget()),
				getDialect(), getOptions().isDecorateSchemaName());
		var plan = new PostgresSchemaObjectDiff((Schema) difference.getOriginal(), (Schema) difference.getTarget(),
				externalValues, getDialect());
		var original = ((Schema) difference.getOriginal()).clone();
		var target = ((Schema) difference.getTarget()).clone();
		original.setDialect(getDialect());
		target.setDialect(getDialect());
		stripExtensionMembers(original);
		stripExtensionMembers(target);
		if (partitions.handled()) {
			PostgresPartitionChanges.keepOriginal(original, target);
		}
		// the comparison is made again with the equals handler of the difference, so
		// that its options (such as comparePartitions) still apply
		var nativeSql = super.createDiffSql(diff(original, target, difference));
		PostgresRecreatedViews.restore(nativeSql, List.of(target), getSqlFactoryRegistry());
		var result = compose(plan, nativeSql);
		result = new java.util.ArrayList<>(
				dev.sqlapp.data.db.sql.NamedTypeDependencyOrder.orderDiffOperations(original, target, result));
		result.addAll(0, partitions.first());
		result.addAll(partitions.last());
		return result;
	}

	/** Compares again with the equals handler that made {@code difference}. */
	static <T extends dev.sqlapp.data.schemas.DbObject<T>> DbObjectDifference diff(T original, T target,
			DbObjectDifference difference) {
		var handler = difference.getUsedEqualsHandler();
		return handler == null ? original.diff(target) : original.diff(target, handler);
	}

	static void stripExtensionMembers(Schema schema) {
		schema.getSpecifics().remove(dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects.SPECIFICS_KEY);
		for (var value : schema.toMap().values()) {
			if (value instanceof dev.sqlapp.data.schemas.AbstractSchemaObjectCollection<?> collection) {
				collection.removeIf(object -> object.getSpecifics().containsKey("postgres.extension"));
			}
		}
	}

	static List<SqlOperation> compose(PostgresSchemaObjectDiff plan, List<SqlOperation> nativeSql) {
		var result = new java.util.ArrayList<SqlOperation>();
		var remaining = new java.util.ArrayList<>(nativeSql);
		// A rule or trigger goes before its table or view and comes back after every relation its
		// actions may use.
		move(remaining, result,
				operation -> operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.DROP && isRuleOrTrigger(operation));
		var rulesAndTriggers = new java.util.ArrayList<SqlOperation>();
		move(remaining, rulesAndTriggers, PostgresAlterSchemaFactory::isRuleOrTrigger);
		move(remaining, result,
				operation -> operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.DROP && isView(operation));
		var prerequisites = new java.util.ArrayList<SqlOperation>();
		var families = new java.util.ArrayList<SqlOperation>();
		for (var operation : plan.drops) {
			String sql = operation.getSqlText();
			if (sql.startsWith("DROP OPERATOR FAMILY"))
				families.add(operation);
			else if (sql.startsWith("DROP COLLATION") || sql.startsWith("DROP EXTENSION") || sql.startsWith("DROP SERVER")
					|| sql.startsWith("DROP USER MAPPING") || sql.startsWith("DROP FOREIGN DATA WRAPPER"))
				prerequisites.add(operation);
			else
				result.add(operation);
		}
		// An index needs its operator class, a class its operators, and an operator its function.
		// Dropping a family also drops its classes, so they go first.
		if (remaining.stream().anyMatch(operation -> isDropOf(operation, dev.sqlapp.data.schemas.OperatorClass.class))) {
			move(remaining, result, operation -> isDropOf(operation, dev.sqlapp.data.schemas.Table.class)
					|| isDropOf(operation, dev.sqlapp.data.schemas.Index.class));
			move(remaining, result, operation -> isDropOf(operation, dev.sqlapp.data.schemas.OperatorClass.class));
		}
		result.addAll(families);
		move(remaining, result, operation -> isDropOf(operation, dev.sqlapp.data.schemas.Operator.class));
		move(remaining, result, operation -> operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.DROP
				&& !operation.getSqlText().stripLeading().startsWith("DROP SCHEMA "));
		result.addAll(prerequisites);
		move(remaining, result, operation -> operation.getSqlText().stripLeading().startsWith("DROP SCHEMA "));
		move(remaining, result,
				operation -> operation.getSqlText().stripLeading().startsWith("CREATE SCHEMA ")
						|| operation.getOriginal() instanceof dev.sqlapp.data.schemas.Role
						|| operation.getOriginal() instanceof dev.sqlapp.data.schemas.User);
		var before = new java.util.ArrayList<>(plan.before);
		move(before, result,
				operation -> operation.getSqlText().startsWith("CREATE EXTENSION")
						|| operation.getSqlText().startsWith("ALTER EXTENSION")
						|| operation.getSqlText().startsWith("CREATE COLLATION")
						|| operation.getSqlText().startsWith("ALTER COLLATION"));
		move(remaining, result, operation -> {
			var object = operation.getOriginal() != null ? operation.getOriginal() : operation.getTarget();
			return object instanceof dev.sqlapp.data.schemas.Type || object instanceof dev.sqlapp.data.schemas.Domain
					|| object instanceof dev.sqlapp.data.schemas.Sequence
					|| object instanceof dev.sqlapp.data.schemas.Function
					|| object instanceof dev.sqlapp.data.schemas.Procedure;
		});
		result.addAll(before);
		// ALTER OPERATOR can name a commutator or negator that is created in the same change.
		var alteredOperators = new java.util.ArrayList<SqlOperation>();
		move(remaining, alteredOperators,
				operation -> operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.ALTER
						&& operation.getTarget() instanceof dev.sqlapp.data.schemas.Operator
						|| operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.ALTER
								&& operation.getOriginal() instanceof dev.sqlapp.data.schemas.Operator);
		int afterCreates = 0;
		for (int i = 0; i < remaining.size(); i++) {
			if (remaining.get(i).getSqlType() == dev.sqlapp.data.db.sql.SqlType.CREATE
					&& (remaining.get(i).getOriginal() instanceof dev.sqlapp.data.schemas.Operator
							|| remaining.get(i).getTarget() instanceof dev.sqlapp.data.schemas.Operator))
				afterCreates = i + 1;
		}
		remaining.addAll(afterCreates, alteredOperators);
		var views = new java.util.ArrayList<SqlOperation>();
		for (var operation : remaining) {
			if (isView(operation))
				views.add(operation);
			else
				result.add(operation);
		}
		result.addAll(plan.foreignTables);
		result.addAll(views);
		result.addAll(rulesAndTriggers);
		result.addAll(plan.after);
		return result;
	}

	private static boolean isDropOf(SqlOperation operation, Class<?> type) {
		return operation.getSqlType() == dev.sqlapp.data.db.sql.SqlType.DROP
				&& (type.isInstance(operation.getOriginal()) || type.isInstance(operation.getTarget()));
	}

	private static boolean isRuleOrTrigger(SqlOperation operation) {
		return operation.getOriginal() instanceof dev.sqlapp.data.schemas.Rule
				|| operation.getTarget() instanceof dev.sqlapp.data.schemas.Rule
				|| operation.getOriginal() instanceof dev.sqlapp.data.schemas.Trigger
				|| operation.getTarget() instanceof dev.sqlapp.data.schemas.Trigger;
	}

	private static boolean isView(SqlOperation operation) {
		return operation.getOriginal() instanceof dev.sqlapp.data.schemas.View
				|| operation.getTarget() instanceof dev.sqlapp.data.schemas.View
				|| operation.getOriginal() instanceof dev.sqlapp.data.schemas.MaterializedView
				|| operation.getTarget() instanceof dev.sqlapp.data.schemas.MaterializedView;
	}

	private static void move(List<SqlOperation> source, List<SqlOperation> target,
			java.util.function.Predicate<SqlOperation> predicate) {
		var iterator = source.iterator();
		while (iterator.hasNext()) {
			var operation = iterator.next();
			if (predicate.test(operation)) {
				target.add(operation);
				iterator.remove();
			}
		}
	}
}
