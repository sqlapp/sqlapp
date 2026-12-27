/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlSchema800Reader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.db.metadata.ViewReader;

/** MySQL 8.0 schema reader adjusted for OceanBase catalog differences. */
public class OceanBaseMySqlSchemaReader extends MySqlSchema800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new OceanBaseMySqlTableReader(getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new OceanBaseMySqlViewReader(getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return getDialect() instanceof OceanBaseMySql43 ? new OceanBaseMySqlMaterializedViewReader(getDialect()) : null;
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new OceanBaseMySqlFunctionReader(getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new OceanBaseMySqlProcedureReader(getDialect());
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new OceanBaseMySqlSequenceReader(getDialect());
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new OceanBaseMySqlTriggerReader(getDialect());
	}
}
