/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-informix.
 */
package dev.sqlapp.data.db.dialect.informix.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcSchemaReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.SynonymReader;

/** Informix JDBC schema reader. */
public class InformixSchemaReader extends JdbcSchemaReader {
	public InformixSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new InformixTableReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.TypeReader newTypeReader() {
		return new InformixRowTypeReader(getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new InformixViewReader(getDialect());
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new InformixTriggerReader(getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new InformixProcedureReader(getDialect());
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new InformixFunctionReader(getDialect());
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new InformixSequenceReader(getDialect());
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return new InformixSynonymReader(getDialect());
	}
}
