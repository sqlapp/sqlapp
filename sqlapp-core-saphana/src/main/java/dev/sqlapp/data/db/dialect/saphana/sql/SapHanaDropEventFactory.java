/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Event;

/** {@code DROP SCHEDULER JOB}. */
public class SapHanaDropEventFactory extends AbstractDropNamedObjectFactory<Event, SapHanaSqlBuilder> {
	@Override
	protected void addDropObject(final Event job, final SapHanaSqlBuilder builder) {
		builder._add("DROP SCHEDULER JOB ").name(job, getOptions().isDecorateSchemaName());
	}
}
