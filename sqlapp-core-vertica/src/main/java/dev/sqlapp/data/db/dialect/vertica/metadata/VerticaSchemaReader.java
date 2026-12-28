/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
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
import dev.sqlapp.util.DateUtils;

/**
 * Virtica Schema Reader
 * 
 * @author satoh
 * 
 */
public class VerticaSchemaReader extends SchemaReader {

	protected VerticaSchemaReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Schema> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Schema> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Schema obj = createSchema(rs);
				result.add(obj);
			}
		});
		return result;
	}

	protected Schema createSchema(ExResultSet rs) throws SQLException {
		Schema obj = new Schema(getString(rs, SCHEMA_NAME));
		obj.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
		obj.setId(rs.getString("SCHEMA_ID"));
		obj.setRemarks(this.getString(rs, "COMMENT"));
		setSpecifics(rs, "SYSTEM_SCHEMA_CREATOR", obj);
		setSpecifics(rs, "SCHEMA_OWNER", obj);
		setSpecifics(rs, "IS_SYSTEM_SCHEMA", obj);
		return obj;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("schemas.sql");
	}

	@Override
	protected void setSchemaBefore(Connection connection, Schema schema) {
	}

	@Override
	protected TableReader newTableReader() {
		return new VerticaTableReader(this.getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new VerticaViewReader(this.getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return null;
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new VerticaSequenceReader(this.getDialect());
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
	protected TypeReader newTypeReader() {
		return null;
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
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
		return new VerticaFunctionReader(this.getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return null;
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
	protected TriggerReader newTriggerReader() {
		return null;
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
