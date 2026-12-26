package dev.sqlapp.data.db.command.maintenance;

import java.sql.Connection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.jdbc.sql.SqlComparisonOperator;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.parameter.ParametersContextBuilder;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Reads the tables of row purge policies with their columns, constraints and
 * indexes, in one read for all of them. A policy without a schema is looked up
 * in every schema, so that an ambiguous name is found and reported.
 */
public final class RowPurgeCatalogReader {

	private RowPurgeCatalogReader() {
	}

	public static List<Table> read(final Connection connection, final Dialect dialect,
			final List<RowPurgePolicy> policies) {
		if (policies.isEmpty()) {
			return List.of();
		}
		final SchemaReader schemaReader = dialect.getCatalogReader().getSchemaReader();
		final Set<String> schemas = new LinkedHashSet<>();
		if (policies.stream().anyMatch(p -> p.schemaName() == null)) {
			for (final Schema schema : schemaReader.getAll(connection)) {
				schemas.add(schema.getName());
			}
		} else {
			policies.forEach(p -> schemas.add(p.schemaName()));
		}
		final Set<String> tables = new LinkedHashSet<>();
		policies.forEach(p -> tables.add(p.tableName()));
		if (schemas.isEmpty()) {
			return List.of();
		}
		final TableReader tableReader = schemaReader.getTableReader();
		final ParametersContext context = ParametersContextBuilder.create()
				.schemaName(SqlComparisonOperator.IN, schemas.toArray(new String[0]))
				.tableName(SqlComparisonOperator.IN, tables.toArray(new String[0])).build();
		return tableReader.getAllFull(connection, context);
	}
}
