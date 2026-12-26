/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.sql;

import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.Synonym;

public class EdbOracleDropSynonymFactory extends AbstractDropNamedObjectFactory<Synonym, PostgresSqlBuilder> {
	@Override
	protected void addDropObject(Synonym object, PostgresSqlBuilder builder) {
		builder.drop().synonym().name(object, true);
	}
}
