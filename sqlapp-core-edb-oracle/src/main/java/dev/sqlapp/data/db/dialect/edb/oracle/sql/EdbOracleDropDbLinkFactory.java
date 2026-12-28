/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.sql;

import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.DbLink;

public class EdbOracleDropDbLinkFactory extends AbstractDropNamedObjectFactory<DbLink, PostgresSqlBuilder> {
	@Override
	protected void addDropObject(DbLink object, PostgresSqlBuilder builder) {
		builder.drop().space()._add("DATABASE LINK").space().name(object.getName());
	}
}
