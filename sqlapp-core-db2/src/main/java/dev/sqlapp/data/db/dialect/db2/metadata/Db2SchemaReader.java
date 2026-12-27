/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-db2.
 *
 * sqlapp-core-db2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-db2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-db2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.db2.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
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
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.DateUtils;

public class Db2SchemaReader extends SchemaReader {

	protected Db2SchemaReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Schema> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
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

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("schemas.sql");
		return node;
	}

	protected Schema createSchema(ExResultSet rs) throws SQLException {
		Schema obj = new Schema(getString(rs, SCHEMA_NAME));
		obj.setRemarks(getString(rs, REMARKS));
		obj.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
		return obj;
	}

	@Override
	protected TableReader newTableReader() {
		return new Db2TableReader(this.getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new Db2ViewReader(this.getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return new Db2MaterializedViewReader(getDialect());
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new Db2SequenceReader(this.getDialect());
	}

	@Override
	protected DbLinkReader newDbLinkReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected DomainReader newDomainReader() {
		return new Db2DomainReader(this.getDialect());
	}

	@Override
	protected TypeReader newTypeReader() {
		return new Db2TypeReader(this.getDialect());
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return new Db2SynonymReader(this.getDialect());
	}

	@Override
	protected TableLinkReader newTableLinkReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected RuleReader newRuleReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new Db2FunctionReader(this.getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new Db2ProcedureReader(this.getDialect());
	}

	@Override
	protected PackageReader newPackageReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected PackageBodyReader newPackageBodyReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected ConstantReader newConstantReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new Db2TriggerReader(this.getDialect());
	}

	@Override
	protected MaterializedViewLogReader newMaterializedViewLogReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected XmlSchemaReader newXmlSchemaReader() {
		// TODO Auto-generated method stub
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
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected EventReader newEventReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected DimensionReader newDimensionReader() {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	protected MaskReader newMaskReader() {
		return null;
	}

}
