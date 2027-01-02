/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.hsql.metadata;

import java.sql.Connection;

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
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.data.schemas.Schema;
import java.sql.SQLException;
import java.util.ArrayList;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies.ObjectId;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies.Dependency;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * HSQLのスキーマ読み込み
 * 
 * @author satoh
 * 
 */
public class HsqlSchemaReader extends AbstractISSchemaReader {

	protected HsqlSchemaReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean isSystemSchema(final String name) {
		return java.util.Arrays.asList(getDialect().getSystemSchema()).contains(name);
	}

	@Override
	protected SqlNode getSqlNode(final ProductVersionInfo productVersionInfo) {
		return productVersionInfo.getMajorVersion() >= 2 ? getSqlNodeCache().getString("schemas2.sql")
				: super.getSqlNode(productVersionInfo);
	}

	/** An owner is recorded only when it is not an administrator. */
	@Override
	protected Schema createSchema(final ExResultSet rs) throws SQLException {
		final Schema schema = super.createSchema(rs);
		if (rs.contains("NON_ADMIN_OWNER") && rs.getString("NON_ADMIN_OWNER") != null) {
			schema.getSpecifics().put("SCHEMA_OWNER", rs.getString("NON_ADMIN_OWNER"));
		}
		return schema;
	}

	@Override
	protected void setSchemaBefore(Connection connection, Schema schema) {
		schema.setCharacterSemantics(CharacterSemantics.Char);
	}

	@Override
	protected void setSchemaAfter(Connection connection, Schema schema) {
		HsqlDdlDependencies.set(schema, getDependencies(connection, schema.getName()));
	}

	/**
	 * Reads the full visible dependency graph in one catalog query (HSQLDB 2.x).
	 */
	public java.util.List<Dependency> getDependencies(Connection connection) {
		return getDependencies(connection, null);
	}

	private java.util.List<Dependency> getDependencies(Connection connection, String schemaName) {
		if (getProductVersionInfo(connection).getMajorVersion() < 2)
			return java.util.List.of();
		var dependencies = new ArrayList<Dependency>();
		var context = new ParametersContext();
		context.put("schemaName", schemaName);
		execute(connection, getSqlNodeCache().getString("dependencies.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				dependencies.add(new Dependency(
						new ObjectId(getString(rs, "OBJECT_KIND").strip(), getString(rs, "OBJECT_SCHEMA"),
								getString(rs, "OBJECT_NAME")),
						new ObjectId(getString(rs, "REFERENCED_KIND").strip(), getString(rs, "REFERENCED_SCHEMA"),
								getString(rs, "REFERENCED_NAME"))));
			}
		});
		return java.util.List.copyOf(dependencies);
	}

	@Override
	protected TableReader newTableReader() {
		return new HsqlTableReader(this.getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new HsqlViewReader(this.getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return null;
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return new HsqlSequenceReader(this.getDialect());
	}

	@Override
	protected DbLinkReader newDbLinkReader() {
		return null;
	}

	@Override
	protected DomainReader newDomainReader() {
		return new HsqlDomainReader(this.getDialect());
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return new HsqlSynonymReader(this.getDialect());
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
		return new HsqlFunctionReader(this.getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new HsqlProcedureReader(this.getDialect());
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
		return new HsqlTypeReader(this.getDialect());
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return new HsqlTriggerReader(this.getDialect());
	}

	@Override
	protected ConstantReader newConstantReader() {
		return null;
	}

	@Override
	protected MaterializedViewLogReader newMaterializedViewLogReader() {
		return null;
	}

	@Override
	protected XmlSchemaReader newXmlSchemaReader() {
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
