/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.PublicDbLink;

/** {@code DROP REMOTE SOURCE}, which fails while virtual tables still use it. */
public class SapHanaDropPublicDbLinkFactory extends AbstractDropNamedObjectFactory<PublicDbLink, SapHanaSqlBuilder> {
	@Override
	protected void addDropObject(final PublicDbLink source, final SapHanaSqlBuilder builder) {
		builder._add("DROP REMOTE SOURCE ").name(source.getName());
	}
}
