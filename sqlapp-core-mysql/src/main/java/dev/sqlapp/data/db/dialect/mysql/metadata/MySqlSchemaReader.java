/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mysql.metadata;

import static dev.sqlapp.util.DbUtils.getStringValue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.information_schema.metadata.AbstractISSchemaReader;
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
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.db.metadata.TableLinkReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.db.metadata.TypeBodyReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.db.metadata.XmlSchemaReader;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * MySqlのスキーマ読み込み
 * 
 * @author satoh
 * 
 */
public class MySqlSchemaReader extends AbstractISSchemaReader {

	public MySqlSchemaReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Schema> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		var schemas = super.doGetAll(connection, context, productVersionInfo);
		if (!schemas.isEmpty()) {
			// This is connection/server metadata, not a query for each schema/table.
			String mode = getStringValue(connection, "SELECT CAST(@@lower_case_table_names AS CHAR)");
			if (!Set.of("0", "1", "2").contains(mode))
				throw new IllegalStateException("Cannot establish MySQL table-name case semantics");
			for (var schema : schemas)
				schema.setCaseSensitive("0".equals(mode));
		}
		return schemas;
	}

	@Override
	protected Schema createSchema(ExResultSet rs) throws SQLException {
		Schema obj = super.createSchema(rs);
		obj.setCharacterSet(getString(rs, "DEFAULT_CHARACTER_SET_NAME"));
		obj.setCollation(getString(rs, "DEFAULT_COLLATION_NAME"));
		MySqlUtils.setCharacterSemantics(obj);
		return obj;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.db.dialect.metadata.AbstractSchemaReader#getCurrentSchemaName
	 * (java.sql.Connection)
	 */
	@Override
	public String getCurrentSchemaName(Connection connection) throws SQLException {
		return getStringValue(connection, "select DATABASE()");
	}

	@Override
	protected TableReader newTableReader() {
		return new MySqlTableReader(this.getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new MySqlViewReader(this.getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return null;
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return null;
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
		return new MySqlFunction553Reader(this.getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new MySqlProcedure553Reader(this.getDialect());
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
		return null;
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new MySqlTriggerReader(this.getDialect());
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
	protected ExternalTableReader newExternalTableReader() {
		return null;
	}

	@Override
	protected OperatorClassReader newOperatorClassReader() {
		return null;
	}

	@Override
	protected EventReader newEventReader() {
		return new MySqlEventReader(this.getDialect());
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
