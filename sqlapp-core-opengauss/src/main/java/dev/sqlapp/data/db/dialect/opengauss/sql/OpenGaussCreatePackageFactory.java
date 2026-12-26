/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreatePackageFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.State;

/**
 * Creates an openGauss package specification from its complete
 * {@code definition}.
 * <p>
 * Replacing a specification deletes the package body, so a changed
 * specification is followed by its body again.
 * </p>
 */
public class OpenGaussCreatePackageFactory extends AbstractCreatePackageFactory<PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getState() != State.Modified) {
			return super.createDiffSql(difference);
		}
		if (difference.toDifference().getChangedProperties(getDialect()).isEmpty()) {
			return List.of();
		}
		final Package before = difference.getOriginal(Package.class);
		final Package after = difference.getTarget(Package.class);
		final var result = new ArrayList<SqlOperation>();
		result.add(createOperation(definition(after), SqlType.ALTER, before, after));
		if (after.getBody() != null) {
			result.add(createOperation(OpenGaussCreatePackageBodyFactory.definition(after.getBody()), SqlType.ALTER,
					before, after));
		}
		return result;
	}

	@Override
	protected void addCreateObject(final Package obj, final PostgresSqlBuilder builder) {
		builder._add(definition(obj));
	}

	static String definition(final Package obj) {
		return OpenGaussCreatePackageBodyFactory.complete(obj.getDefinition(), "PACKAGE", obj.getName());
	}
}
