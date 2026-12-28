/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ColumnSelectionStrategy;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.EntityBinding.PropertyBinding;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads entities by primary key with the dialect's SELECT factory. */
final class EntityReader {

	private record PlanKey(EntityBinding binding, Dialect dialect) {
	}

	/** @param projection the selected columns, in SELECT order */
	private record Plan(Table projection, SqlNode node) {
	}

	private final SqlappJdbcClient client;
	private final ConcurrentMap<PlanKey, Plan> plans = new ConcurrentHashMap<>();

	EntityReader(final SqlappJdbcClient client) {
		this.client = client;
	}

	static String identity(final EntityBinding binding) {
		return "find:" + binding.tableIdentity();
	}

	/** Maps the projection, whose columns are in table order. */
	<T> ResultMappingPlan<T> mapper(final Class<T> type, final EntityBinding binding) {
		final List<PropertyBinding> columns = binding.table().getColumns().stream()
				.map(column -> binding.propertyForColumn(column.getName())).filter(property -> property != null)
				.toList();
		return ResultMappingPlan.ofColumns(client.metadata(type), columns, client.converters(), identity(binding));
	}

	/** Key values by column name, converted to the column types. */
	static Map<String, Object> keyColumns(final EntityBinding binding, final Object key) {
		final List<PropertyBinding> properties = binding.keys();
		if (properties.isEmpty()) {
			throw new MappingException(binding.table().getPrimaryKeyConstraint() == null
					? "Table " + binding.tableIdentity() + " has no primary key in the Schema; use SQL to read "
							+ binding.type().getName()
					: "The primary key of " + binding.tableIdentity() + " is not mapped by "
							+ binding.type().getName());
		}
		final List<String> names = properties.stream().map(PropertyBinding::name).toList();
		final Map<?, ?> values;
		if (key instanceof final Map<?, ?> map) {
			if (!map.keySet().equals(new HashSet<>(names))) {
				throw new IllegalArgumentException("The key of " + binding.type().getName()
						+ " must name exactly the properties " + names + ", not " + map.keySet());
			}
			values = map;
		} else if (names.size() > 1) {
			throw new IllegalArgumentException("The key of " + binding.type().getName() + " has the properties " + names
					+ "; supply them as a Map");
		} else if (key == null) {
			throw nullKey(binding, names.get(0));
		} else {
			values = Map.of(names.get(0), key);
		}
		final Map<String, Object> result = new LinkedHashMap<>();
		for (final PropertyBinding property : properties) {
			final Object value = values.get(property.name());
			if (value == null) {
				throw nullKey(binding, property.name());
			}
			result.put(property.column().getName(), convert(binding, property, value));
		}
		return result;
	}

	private static IllegalArgumentException nullKey(final EntityBinding binding, final String property) {
		return new IllegalArgumentException("Key property " + binding.type().getName() + "." + property + " is null");
	}

	/**
	 * Converts a key value like an object write does, but refuses a number that the
	 * conversion would change: it would find another row.
	 */
	private static Object convert(final EntityBinding binding, final PropertyBinding property, final Object value) {
		final Column column = property.column();
		final String label = "Key property " + binding.type().getName() + "." + property.name();
		final Object converted;
		try {
			converted = column.getConverter().convertObject(value);
		} catch (final RuntimeException e) {
			throw new IllegalArgumentException(label + " cannot be converted from " + value.getClass().getName()
					+ " to the type of column " + column.getName() + ": " + e.getMessage(), e);
		}
		if (converted == null || value instanceof Number && isIntegral(converted) && !sameNumber(value, converted)) {
			throw new IllegalArgumentException(label + " has a value of type " + value.getClass().getName()
					+ " that column " + column.getName() + " cannot represent");
		}
		return converted;
	}

	private static boolean isIntegral(final Object value) {
		return value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte
				|| value instanceof BigInteger;
	}

	private static boolean sameNumber(final Object value, final Object converted) {
		try {
			return new BigDecimal(value.toString()).compareTo(new BigDecimal(converted.toString())) == 0;
		} catch (final NumberFormatException e) {
			return false; // NaN or infinity
		}
	}

	<T> Optional<T> find(final EntityBinding binding, final Map<String, Object> keyColumns,
			final ResultMappingPlan<T> mapper, final Connection connection, final Dialect dialect) throws SQLException {
		final Plan plan = plans.computeIfAbsent(new PlanKey(binding, dialect), EntityReader::createPlan);
		final Row row = plan.projection().newRow();
		keyColumns.forEach(row::put);
		final String identity = identity(binding);
		try (EvaluatedSql evaluated = EvaluatedSql.of(plan.node().eval(row, SqlEvaluationOptions.of(dialect)), identity,
				dialect)) {
			evaluated.log(client.sqlLog());
			try (PreparedStatement statement = evaluated.prepareQuery(connection, null, null);
					ResultSet resultSet = statement.executeQuery()) {
				if (!resultSet.next()) {
					return Optional.empty();
				}
				final T entity = mapper.mapRow(resultSet, 0);
				if (resultSet.next()) {
					throw new IncorrectResultSizeException("0 or 1", 2, identity);
				}
				return Optional.of(entity);
			} catch (final SQLException | RuntimeException e) {
				throw evaluated.failure(e);
			}
		} catch (final IOException e) {
			throw new SqlappJdbcException("Cannot release evaluated bind resources", identity, e);
		}
	}

	private static Plan createPlan(final PlanKey key) {
		final EntityBinding binding = key.binding();
		final Table table = binding.table();
		final Table projection = EntityWriter.projection(table, binding.properties());
		projection.setPrimaryKey(table.getPrimaryKeyConstraint().getName(), binding.keys().stream()
				.map(p -> projection.getColumns().get(p.column().getName())).toArray(Column[]::new));
		final SqlFactoryRegistry registry = key.dialect().createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		final var tableOptions = registry.getTableOptions();
		tableOptions.setSelectAllColumnAsAsterisk(false);
		tableOptions.setUpdateKeyColumnsMatchingStrategy(t -> ColumnSelectionStrategy.PRIMARY_KEY);
		final List<SqlNode> nodes;
		try {
			nodes = registry.createSqlNodes(projection, SqlType.SELECT);
		} catch (final RuntimeException e) {
			throw new MappingException(
					key.dialect() + " cannot generate a SELECT for " + binding.tableIdentity() + ": " + e, e);
		}
		if (nodes.size() != 1) {
			throw new MappingException(key.dialect() + " generated " + nodes.size() + " SELECT statements for "
					+ binding.tableIdentity() + "; exactly one is required");
		}
		return new Plan(projection, nodes.get(0));
	}
}
