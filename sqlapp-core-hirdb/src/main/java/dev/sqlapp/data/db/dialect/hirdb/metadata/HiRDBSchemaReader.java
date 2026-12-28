/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */

package dev.sqlapp.data.db.dialect.hirdb.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ConstantReader;
import dev.sqlapp.data.db.metadata.DbLinkReader;
import dev.sqlapp.data.db.metadata.DimensionReader;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.db.metadata.EventReader;
import dev.sqlapp.data.db.metadata.ExternalTableReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.MaskReader;
import dev.sqlapp.data.db.metadata.MaterializedViewLogReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.db.metadata.OperatorClassReader;
import dev.sqlapp.data.db.metadata.OperatorReader;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.RuleReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.db.metadata.TableLinkReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.db.metadata.TypeBodyReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.db.metadata.XmlSchemaReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;

/** HiRDB Version 10 metadata hierarchy. */
public class HiRDBSchemaReader extends SchemaReader {

	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 * 
	 */

	protected HiRDBSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	/** Read the server's authorization identifier, preserving its canonical case. */
	@Override
	public String getCurrentSchemaName(final Connection connection) throws java.sql.SQLException {
		// Type4 10-00 lacks Connection.getSchema(); getUserName() preserves login case
		// rather than server identifier case. This dictionary table always has one row.
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT USER FROM MASTER.SQL_TABLES"
						+ " WHERE TABLE_SCHEMA='MASTER' AND TABLE_NAME='SQL_TABLES'")) {
			if (!rows.next())
				throw new java.sql.SQLException("HiRDB current-schema query returned no row");
			String name = rows.getString(1);
			if (name == null || name.isBlank() || rows.next())
				throw new java.sql.SQLException("HiRDB current-schema query must return one non-empty identifier");
			return name;
		}
	}

	@Override
	protected List<Schema> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Schema> result = list();
		execute(connection, getSqlNodeCache().getString("schemas.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(dev.sqlapp.jdbc.ExResultSet rs) throws java.sql.SQLException {
				String name = getString(rs, "TABLE_SCHEMA");
				if (!getReaderOptions().isExcludeSystemObjects() || !"MASTER".equals(name))
					result.add(new Schema(name));
			}
		});
		return result;
	}

	@Override
	protected TableReader newTableReader() {
		return new HiRDBTableReader(getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new HiRDBViewReader(getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return null;
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new HiRDBSequenceReader(getDialect());
	}

	@Override
	protected DbLinkReader newDbLinkReader() {
		return null;
	}

	@Override
	protected DomainReader newDomainReader() {
		return null;
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return null;
	}

	@Override
	protected TableLinkReader newTableLinkReader() {
		return null;
	}

	@Override
	protected RuleReader newRuleReader() {
		return null;
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new HiRDBFunctionReader(getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new HiRDBProcedureReader(getDialect());
	}

	@Override
	protected PackageReader newPackageReader() {
		return null;
	}

	@Override
	protected PackageBodyReader newPackageBodyReader() {
		return null;
	}

	@Override
	protected TypeReader newTypeReader() {
		return new HiRDBTypeReader(getDialect());
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new HiRDBTriggerReader(getDialect());
	}

	@Override
	protected ConstantReader newConstantReader() {
		return null;
	}

	@Override
	protected XmlSchemaReader newXmlSchemaReader() {
		return null;
	}

	@Override
	protected MaterializedViewLogReader newMaterializedViewLogReader() {
		return null;
	}

	@Override
	protected OperatorReader newOperatorReader() {
		return null;
	}

	@Override
	protected OperatorClassReader newOperatorClassReader() {
		return null;
	}

	@Override
	protected ExternalTableReader newExternalTableReader() {
		return null;
	}

	@Override
	protected EventReader newEventReader() {
		return null;
	}

	@Override
	protected DimensionReader newDimensionReader() {
		return null;
	}

	@Override
	protected MaskReader newMaskReader() {
		return null;
	}
}
