/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.PublicSynonym;

public class OracleDropPublicSynonymFactory extends AbstractDropNamedObjectFactory<PublicSynonym, OracleSqlBuilder> {
	@Override
	protected void addDropObject(PublicSynonym synonym, OracleSqlBuilder builder) {
		builder.drop().public_().synonym().space().name(synonym);
	}
}
