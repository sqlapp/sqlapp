/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Synonym;

/** SQL Server has no ALTER SYNONYM; replace only an explicitly changed target. */
public class SqlServer2005AlterSynonymFactory extends SimpleSqlFactory<Synonym, SqlServerSqlBuilder> {
	private static final Set<String> TARGET_PROPERTIES = Set.of(SchemaProperties.OBJECT_NAME.getLabel(),
			SchemaProperties.OBJECT_SCHEMA_NAME.getLabel());

	@Override
	public List<SqlOperation> createSql(final Synonym obj) {
		throw new IllegalArgumentException("SQL Server synonym ALTER requires original.diff(target)");
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (!(difference.getOriginal() instanceof Synonym original)
				|| !(difference.getTarget() instanceof Synonym target))
			throw new IllegalArgumentException("SQL Server synonym ALTER requires two synonyms");
		if (!Objects.equals(original.getName(), target.getName())
				|| !Objects.equals(original.getSchemaName(), target.getSchemaName())
				|| !Objects.equals(original.getCatalogName(), target.getCatalogName()))
			throw new IllegalArgumentException("SQL Server synonym replacement does not rename or move synonyms");
		final var properties = difference.toDifference().getChangedProperties(getDialect());
		for (final String property : properties.keySet())
			if (!TARGET_PROPERTIES.contains(property))
				throw new IllegalArgumentException("SQL Server synonym replacement supports only target changes: " + property);
		if (properties.isEmpty())
			return List.of();
		// Validate the replacement before returning any destructive SQL.
		final var replacement = getSqlFactoryRegistry().createSql(target, SqlType.CREATE);
		final List<SqlOperation> result = new ArrayList<>(
				getSqlFactoryRegistry().createSqlRequired(original, SqlType.DROP));
		final var drop = result.getFirst();
		drop.setSqlText("-- WARNING: Recreating this synonym removes object permissions, explicit ownership and extended properties; restore them after CREATE.\n"
				+ drop.getSqlText());
		result.addAll(replacement);
		return result;
	}
}
