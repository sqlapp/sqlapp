/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.Postgres170;
import dev.sqlapp.data.db.dialect.postgres.Postgres95;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Operator;

/**
 * Changes an operator with {@code ALTER OPERATOR ... SET} where the server can, and
 * drops and creates it again otherwise. PostgreSQL 9.5 can set the estimators;
 * PostgreSQL 17 can also add, but not change or remove, a commutator, a negator,
 * HASHES and MERGES.
 */
public class PostgresAlterOperatorFactory extends PostgresCreateOperatorFactory {

	@Override
	public List<SqlOperation> createSql(Operator obj) {
		throw new UnsupportedOperationException("Operator ALTER requires original.diff(target)");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Operator original = (Operator) difference.getOriginal();
		Operator target = (Operator) difference.getTarget();
		List<String> estimators = list();
		addChange("RESTRICT", restrict(original), restrict(target), estimators);
		addChange("JOIN", join(original), join(target), estimators);
		List<String> links = list();
		addChange("COMMUTATOR", commutator(original), commutator(target), links);
		addChange("NEGATOR", negator(original), negator(target), links);
		boolean onlyAdded = commutator(original).isEmpty() || commutator(original).equals(commutator(target));
		onlyAdded &= negator(original).isEmpty() || negator(original).equals(negator(target));
		onlyAdded &= !original.isHashes() || target.isHashes();
		onlyAdded &= !original.isMerges() || target.isMerges();
		if (original.isHashes() != target.isHashes()) {
			links.add("HASHES");
		}
		if (original.isMerges() != target.isMerges()) {
			links.add("MERGES");
		}
		boolean alterable = signature(original).equals(signature(target)) && function(original).equals(function(target))
				&& (estimators.isEmpty() || getDialect() instanceof Postgres95)
				&& (links.isEmpty() || onlyAdded && getDialect() instanceof Postgres170);
		List<SqlOperation> result = list();
		if (!alterable) {
			result.addAll(getSqlFactoryRegistry().createSql(original, SqlType.DROP));
			result.addAll(getSqlFactoryRegistry().createSql(target, SqlType.CREATE));
			return result;
		}
		estimators.addAll(links);
		if (!estimators.isEmpty()) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder._add("ALTER OPERATOR ")._add(signature(target))._add(" SET (")
					._add(String.join(", ", estimators))._add(")");
			addSql(result, builder, SqlType.ALTER, target);
		}
		return result;
	}

	private static void addChange(String attribute, String before, String after, List<String> changes) {
		if (!before.equals(after)) {
			changes.add(attribute + " = " + (after.isEmpty() ? "NONE" : after));
		}
	}

	private String signature(Operator obj) {
		PostgresSqlBuilder builder = createSqlBuilder();
		PostgresDropOperatorFactory.addSignature(obj, getOptions().isDecorateSchemaName(), getDialect(), builder);
		return builder.toString();
	}

	private String function(Operator obj) {
		PostgresSqlBuilder builder = createSqlBuilder();
		if (obj.getFunctionName() != null) {
			addQualifiedFunctionName(obj, obj.getFunctionSchemaName(), obj.getFunctionName(), builder);
		}
		return builder.toString();
	}

	private String restrict(Operator obj) {
		return estimator(obj.getRestrictFunctionSchemaName(), obj.getRestrictFunctionName());
	}

	private String join(Operator obj) {
		return estimator(obj.getJoinFunctionSchemaName(), obj.getJoinFunctionName());
	}

	private String estimator(String schemaName, String name) {
		PostgresSqlBuilder builder = createSqlBuilder();
		if (name != null) {
			addEstimator(schemaName, name, builder);
		}
		return builder.toString();
	}

	private String commutator(Operator obj) {
		return reference(obj, obj.getCommutativeOperatorSchemaName(), obj.getCommutativeOperatorName());
	}

	private String negator(Operator obj) {
		return reference(obj, obj.getNegationOperatorSchemaName(), obj.getNegationOperatorName());
	}

	private String reference(Operator obj, String schemaName, String name) {
		PostgresSqlBuilder builder = createSqlBuilder();
		if (name != null) {
			addOperatorReference(obj, schemaName, name, builder);
		}
		return builder.toString();
	}
}
