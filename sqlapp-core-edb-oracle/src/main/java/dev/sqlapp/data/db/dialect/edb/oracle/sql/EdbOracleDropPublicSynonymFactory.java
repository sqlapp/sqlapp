/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.sql;

import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.PublicSynonym;

public class EdbOracleDropPublicSynonymFactory
		extends AbstractDropNamedObjectFactory<PublicSynonym, PostgresSqlBuilder> {
	@Override
	protected void addDropObject(PublicSynonym object, PostgresSqlBuilder builder) {
		builder.drop().space()._add("PUBLIC").synonym().name(object);
	}
}
