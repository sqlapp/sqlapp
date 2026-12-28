/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;

public class Oracle23aiSchemaReader extends Oracle12cSchemaReader {

	protected Oracle23aiSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new Oracle23aiTableReader(getDialect());
	}

	@Override
	protected DomainReader newDomainReader() {
		return new Oracle23aiDomainReader(getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new Oracle23aiViewReader(getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return new Oracle23aiMaterializedViewReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.EventReader newEventReader() {
		return new Oracle23aiEventReader(getDialect());
	}
}
