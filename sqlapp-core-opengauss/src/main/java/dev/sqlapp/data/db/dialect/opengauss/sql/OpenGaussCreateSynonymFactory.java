/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSynonymFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Synonym;

/**
 * {@code CREATE OR REPLACE SYNONYM name FOR schema.object}. A changed target is
 * replaced in place; any other change, such as a database link, which openGauss
 * synonyms do not have, is refused.
 */
public class OpenGaussCreateSynonymFactory extends AbstractCreateSynonymFactory<PostgresSqlBuilder> {
	private static final Set<String> REPLACEABLE = Set.of(SchemaProperties.OBJECT_SCHEMA_NAME.getLabel(),
			SchemaProperties.OBJECT_NAME.getLabel());

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getState() == State.Unchanged) {
			return List.of();
		}
		if (difference.getState() != State.Modified) {
			return super.createDiffSql(difference);
		}
		final var properties = difference.toDifference().getChangedProperties(getDialect());
		for (final String property : properties.keySet()) {
			if (!REPLACEABLE.contains(property)) {
				throw new IllegalArgumentException(
						"openGauss synonym replacement supports only target changes: " + property);
			}
		}
		if (properties.isEmpty()) {
			return List.of();
		}
		final Synonym before = difference.getOriginal(Synonym.class);
		final Synonym after = difference.getTarget(Synonym.class);
		final PostgresSqlBuilder builder = createSqlBuilder(getDialect());
		addCreateObject(after, builder);
		return List.of(createOperation(builder.toString(), SqlType.ALTER, before, after));
	}

	@Override
	protected void addCreateObject(final Synonym obj, final PostgresSqlBuilder builder) {
		if (obj.getDbLinkName() != null) {
			throw new IllegalArgumentException("openGauss synonyms have no database link: " + obj.getName());
		}
		if (obj.getObjectName() == null || obj.getObjectName().isBlank()) {
			throw new IllegalArgumentException("Synonym target object is required: " + obj.getName());
		}
		builder.create().or().replace().synonym();
		builder.name(obj, this.getOptions().isDecorateSchemaName());
		builder.space().for_().space().names(obj.getObjectSchemaName(), obj.getObjectName());
	}
}
