/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlSchema800Reader;
import dev.sqlapp.data.db.metadata.EventReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;

/**
 * MySQL 8.0 schema reader adjusted for TiDB: tables with TiDB physical options,
 * sequences, and no stored functions, procedures, triggers or events, which
 * TiDB does not have.
 */
public class TiDbSchemaReader extends MySqlSchema800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new TiDbTableReader(getDialect());
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new TiDbSequenceReader(getDialect());
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return null;
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return null;
	}

	@Override
	protected EventReader newEventReader() {
		return null;
	}
}
