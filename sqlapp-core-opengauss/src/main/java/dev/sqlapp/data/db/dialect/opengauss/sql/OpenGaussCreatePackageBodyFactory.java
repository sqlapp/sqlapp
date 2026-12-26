/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreatePackageBodyFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.State;

/**
 * Creates or replaces an openGauss package body from its complete
 * {@code definition}.
 */
public class OpenGaussCreatePackageBodyFactory extends AbstractCreatePackageBodyFactory<PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getState() != State.Modified) {
			return super.createDiffSql(difference);
		}
		if (difference.toDifference().getChangedProperties(getDialect()).isEmpty()) {
			return List.of();
		}
		final PackageBody after = difference.getTarget(PackageBody.class);
		return List.of(
				createOperation(definition(after), SqlType.ALTER, difference.getOriginal(PackageBody.class), after));
	}

	@Override
	protected void addCreateObject(final PackageBody obj, final PostgresSqlBuilder builder) {
		builder._add(definition(obj));
	}

	static String definition(final PackageBody obj) {
		return complete(obj.getDefinition(), "PACKAGE BODY", obj.getName());
	}

	/** The definition when it is a complete CREATE statement. */
	static String complete(final List<String> definition, final String kind, final String name) {
		final String text = definition == null ? "" : String.join("\n", definition).strip();
		if (!text.matches("(?is)CREATE\\s+(OR\\s+REPLACE\\s+)?" + kind.replace(" ", "\\s+") + "\\s.*")) {
			throw new IllegalArgumentException("An openGauss " + kind.toLowerCase(java.util.Locale.ROOT) + " is created"
					+ " from its complete CREATE " + kind + " statement in definition: " + name);
		}
		return text;
	}
}
