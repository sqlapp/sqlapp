/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.sql;

import java.util.Collections;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DbObjectDifferenceCollection;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;

public interface SqlFactoryRegistry {

	/**
	 * Generate an explicitly requested operation, failing instead of silently
	 * skipping unsupported operations.
	 */
	default <T> List<SqlOperation> createSqlRequired(T object, SqlType type) {
		List<SqlOperation> operations = createSql(java.util.Objects.requireNonNull(object, "object"),
				java.util.Objects.requireNonNull(type, "type"));
		if (operations == null || operations.isEmpty())
			throw new UnsupportedOperationException(
					type + " is unsupported for " + object.getClass().getSimpleName() + " on " + getDialect());
		return operations;
	}

	/** Generate an explicitly requested operation without an object target. */
	default List<SqlOperation> createSqlRequired(SqlType type) {
		List<SqlOperation> operations = createSql(java.util.Objects.requireNonNull(type, "type"));
		if (operations == null || operations.isEmpty())
			throw new UnsupportedOperationException(type + " is unsupported on " + getDialect());
		return operations;
	}

	/**
	 * SqlOperationを生成します
	 * 
	 * @param dbObject
	 * @param sqlType
	 * @return SqlOperation
	 */
	default <T> List<SqlOperation> createSql(T dbObject, SqlType sqlType) {
		SqlFactory<T> sqlFactory = getSqlFactory(dbObject, sqlType);
		if (sqlFactory == null) {
			return Collections.emptyList();
		}
		return sqlFactory.createSql(dbObject);
	}

	default <T> List<SqlNode> createSqlNodes(T dbObject, SqlType sqlType) {
		List<SqlOperation> list = createSql(dbObject, sqlType);
		return list.stream().map(obj -> SqlParser.getInstance().parse(this.getDialect(), obj)).toList();
	}

	/**
	 * SqlOperationを生成します
	 * 
	 * @param sqlType
	 * @return SqlOperation
	 */
	default List<SqlOperation> createSql(SqlType sqlType) {
		SqlFactory<?> sqlFactory = getSqlFactory(sqlType);
		if (sqlFactory == null) {
			return Collections.emptyList();
		}
		return sqlFactory.createSql();
	}

	/**
	 * SqlOperationを生成します
	 * 
	 * @param sqlType
	 * @return SqlOperation
	 */
	default List<SqlOperation> createSql(DbObjectDifference difference, SqlType sqlType) {
		SqlFactory<?> sqlFactory = getSqlFactory(difference, sqlType);
		return sqlFactory.createDiffSql(difference);
	}

	/**
	 * SqlOperationを生成します
	 * 
	 * @param sqlType
	 * @return SqlOperation
	 */
	default <T> List<SqlOperation> createSql(T dbObject, State state) {
		SqlFactory<T> sqlFactory = getSqlFactory(dbObject, state);
		return sqlFactory.createSql(dbObject);
	}

	/**
	 * Difference用Operationを取得します
	 * 
	 * @return Operation
	 */
	default List<SqlOperation> createSql(DbObjectDifference difference) {
		SqlFactory<?> sqlFactory = getSqlFactory(difference);
		return sqlFactory.createDiffSql(difference);
	}

	/**
	 * Batch DDL generation for a complete collection of schema objects, sharing
	 * dependency ordering and named-type validation across the full selection.
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	default List<SqlOperation> createDdlSql(java.util.Collection<? extends dev.sqlapp.data.schemas.DbObject<?>> objects,
			SqlType ddlType) {
		if (!NamedTypeDdlValidator.isDdlType(ddlType)) {
			throw new IllegalArgumentException("createDdlSql requires a DDL SqlType (CREATE, ALTER or DROP): " + ddlType);
		}
		if (objects == null || objects.isEmpty()) {
			return Collections.emptyList();
		}
		final DdlGenerationScope scope = DdlGenerationScope.of(getOptions(), objects);
		NamedTypeDdlValidator.validateAndCollectWarnings(objects, scope);
		final List<dev.sqlapp.data.schemas.DbObject<?>> ordered = new java.util.ArrayList<>(objects);
		if (ddlType == SqlType.CREATE || ddlType == SqlType.DROP) {
			final List<dev.sqlapp.data.schemas.AbstractSchemaObject<?>> schemaObjects = new java.util.ArrayList<>();
			boolean allSchemaObjects = true;
			for (final var obj : ordered) {
				if (obj instanceof dev.sqlapp.data.schemas.AbstractSchemaObject<?> so) {
					schemaObjects.add(so);
				} else {
					allSchemaObjects = false;
					break;
				}
			}
			if (allSchemaObjects && !schemaObjects.isEmpty()) {
				final List<dev.sqlapp.data.schemas.AbstractSchemaObject<?>> sorted = NamedTypeDependencyOrder
						.sortForCreate(schemaObjects);
				if (ddlType == SqlType.DROP) {
					java.util.Collections.reverse(sorted);
				}
				ordered.clear();
				ordered.addAll(sorted);
			}
		}
		final List<SqlOperation> result = CommonUtils.list();
		for (final var dbObject : ordered) {
			final SqlFactory sqlFactory = getSqlFactory(dbObject, ddlType);
			if (sqlFactory != null) {
				result.addAll(sqlFactory.createSql(dbObject, scope));
			}
		}
		return NamedTypeDdlValidator.appendTrailingWarnings(result, scope.toWarningOperations());
	}

	/**
	 * Batch DDL diff generation for a complete difference collection, validating
	 * and ordering operations across the full selection.
	 */
	default List<SqlOperation> createDdlDiffSql(DbObjectDifferenceCollection differences) {
		if (differences == null || differences.getList().isEmpty()) {
			return Collections.emptyList();
		}
		final List<DbObjectDifference> ordered = new java.util.ArrayList<>(differences.getList().size());
		ordered.addAll(differences.getList(State.Deleted));
		ordered.addAll(differences.getList(State.Added, State.Modified));
		return createDdlDiffSql(ordered);
	}

	/**
	 * Batch DDL diff generation for a list of object differences, sharing
	 * {@link DdlGenerationScope} validation and cross-object dependency ordering.
	 */
	default List<SqlOperation> createDdlDiffSql(List<DbObjectDifference> differences) {
		if (differences == null || differences.isEmpty()) {
			return Collections.emptyList();
		}
		final List<dev.sqlapp.data.schemas.DbCommonObject<?>> targetRoots = new java.util.ArrayList<>();
		final java.util.Set<dev.sqlapp.data.schemas.Schema> origSchemas = new java.util.LinkedHashSet<>();
		final java.util.Set<dev.sqlapp.data.schemas.Schema> tgtSchemas = new java.util.LinkedHashSet<>();
		for (final DbObjectDifference difference : differences) {
			if (difference.getOriginal() != null) {
				collectSchemaRoot(difference.getOriginal(), origSchemas);
			}
			if (difference.getTarget() != null) {
				collectSchemaRoot(difference.getTarget(), tgtSchemas);
				if (difference.getTarget() instanceof dev.sqlapp.data.schemas.DbCommonObject<?> tgt) {
					targetRoots.add(tgt);
				}
			}
		}
		final DdlGenerationScope scope = DdlGenerationScope.of(getOptions(), targetRoots);
		List<SqlOperation> result = CommonUtils.list();
		for (final DbObjectDifference difference : differences) {
			final SqlFactory<?> sqlFactory = difference.getOriginal() == null
					? getSqlFactory(difference.getTarget(), SqlType.CREATE)
					: getSqlFactory(difference);
			if (sqlFactory != null) {
				result.addAll(sqlFactory.createDiffSql(difference, scope));
			}
		}
		if (!origSchemas.isEmpty() || !tgtSchemas.isEmpty()) {
			result = NamedTypeDependencyOrder.orderDiffOperations(origSchemas, tgtSchemas, result);
		}
		NamedTypeDdlValidator.validateAndCollectWarnings(targetRoots, scope);
		return NamedTypeDdlValidator.appendTrailingWarnings(result, scope.toWarningOperations());
	}

	private static void collectSchemaRoot(final Object obj,
			final java.util.Set<dev.sqlapp.data.schemas.Schema> schemas) {
		if (obj instanceof dev.sqlapp.data.schemas.Schema s) {
			schemas.add(s);
		} else if (obj instanceof dev.sqlapp.data.schemas.Catalog c) {
			schemas.addAll(c.getSchemas());
		} else if (obj instanceof dev.sqlapp.data.schemas.DbCommonObject<?> d) {
			final dev.sqlapp.data.schemas.Schema ancestor = d.getAncestor(dev.sqlapp.data.schemas.Schema.class);
			if (ancestor != null) {
				schemas.add(ancestor);
			}
		}
	}

	/**
	 * Difference用Operationを取得します
	 * 
	 * @return Operation
	 */
	default List<SqlOperation> createSql(DbObjectDifferenceCollection differences) {
		List<SqlOperation> list = CommonUtils.list();
		for (DbObjectDifference diff : differences.getList(State.Deleted)) {
			list.addAll(this.createSql(diff));
		}
		for (DbObjectDifference diff : differences.getList(State.Added, State.Modified)) {
			list.addAll(this.createSql(diff));
		}
		return list;
	}

	/**
	 * SqlFactoryを取得します
	 * 
	 * @param sqlType
	 * @return Operation
	 */
	<T, U extends SqlFactory<?>> U getSqlFactory(T dbObject, SqlType sqlType);

	/**
	 * SqlFactoryを取得します
	 * 
	 * @param sqlType
	 */
	SqlFactory<?> getSqlFactory(SqlType sqlType);

	/**
	 * Difference用SqlFactoryを取得します
	 * 
	 * @param sqlType
	 * @return SqlOperation
	 */
	<U extends SqlFactory<?>> U getSqlFactory(DbObjectDifference difference, SqlType sqlType);

	/**
	 * SqlFactoryを取得します
	 * 
	 * @param state
	 * @return Operation
	 */
	<T, U extends SqlFactory<?>> U getSqlFactory(T dbObject, State state);

	/**
	 * Difference用Operationを取得します
	 * 
	 * @return Operation
	 */
	<U extends SqlFactory<?>> U getSqlFactory(DbObjectDifference difference);

	Dialect getDialect();

	/**
	 * Registr SQL Facroty
	 * 
	 * @param sqlType
	 * @param sqlFactoryClass
	 */
	void registerSqlFactory(SqlType sqlType, Class<? extends SqlFactory<?>> sqlFactoryClass);

	/**
	 * Registr SQL Facroty
	 * 
	 * @param objectClass     登録対象のDBオブジェクトクラス名
	 * @param sqlType
	 * @param sqlFactoryClass
	 */
	void registerSqlFactory(Class<?> objectClass, SqlType sqlType, Class<? extends SqlFactory<?>> sqlFactoryClass);

	/**
	 * De Registr SQL Facroty
	 * 
	 * @param sqlType
	 */
	void deregisterSqlFactory(SqlType sqlType);

	/**
	 * De Registr SQL Facroty
	 * 
	 * @param objectClass 削除対象のDBオブジェクトクラス名
	 * @param sqlType
	 */
	void deregisterSqlFactory(Class<?> objectClass, SqlType sqlType);

	/**
	 * De Registr SQL Facroty
	 * 
	 * @param objectClass 削除対象のDBオブジェクトクラス名
	 * @param sqlType
	 */
	void deregisterSqlFactory(Class<?> objectClass, SqlType... sqlType);

	/**
	 * De Registr SQL Facroty
	 * 
	 * @param objectClass 削除対象のDBオブジェクトクラス名
	 */
	void deregisterSqlFactory(Class<?> objectClass);

	/**
	 * オプションを取得します
	 * 
	 * @return オプション
	 */
	Options getOptions();

	/**
	 * オプションを登録します
	 * 
	 * @param option オプション
	 */
	void setOptions(Options option);

	/**
	 * Tableオプションを取得します
	 * 
	 * @return オプション
	 */
	TableOptions getTableOptions();

	/**
	 * Tableオプションを登録します
	 * 
	 * @param オプション
	 */
	void setTableOptions(TableOptions option);

}
