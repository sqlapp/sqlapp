/*
	* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
	*
	* This file is part of sqlapp-core-databricks.
	*/
package dev.sqlapp.data.db.dialect.databricks.metadata;

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.AssemblyReader;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.ColumnPrivilegeReader;
import dev.sqlapp.data.db.metadata.DirectoryReader;
import dev.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import dev.sqlapp.data.db.metadata.PartitionFunctionReader;
import dev.sqlapp.data.db.metadata.PartitionSchemeReader;
import dev.sqlapp.data.db.metadata.PublicDbLinkReader;
import dev.sqlapp.data.db.metadata.PublicSynonymReader;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.db.metadata.RolePrivilegeReader;
import dev.sqlapp.data.db.metadata.RoleReader;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.db.metadata.UserPrivilegeReader;
import dev.sqlapp.data.db.metadata.UserReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ProductVersionInfo;

/** Databricks Unity Catalog metadata reader (Runtime 10.4 LTS+). */
public class DatabricksCatalogReader extends CatalogReader {

	public DatabricksCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Catalog> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		DatabricksMetadataSupport.normalize(context);
		final java.util.List<Catalog> result = new java.util.ArrayList<>();
		execute(connection, getSqlNodeCache().getString("catalogs.sql"), context,
				new dev.sqlapp.jdbc.sql.ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(dev.sqlapp.jdbc.ExResultSet rs) throws java.sql.SQLException {
						Catalog catalog = new Catalog(getString(rs, CATALOG_NAME));
						catalog.setRemarks(getString(rs, REMARKS));
						result.add(catalog);
					}
				});
		return result;
	}

	@Override
	public String getCurrentCatalogName(final Connection connection) throws java.sql.SQLException {
		return connection.getCatalog();
	}

	@Override
	protected void setCommonAfter(Connection c, Catalog catalog) {
		((dev.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).applyProductInfo(catalog);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new DatabricksSchemaReader(getDialect());
	}

	@Override
	protected TableSpaceReader newTableSpaceReader() {
		return null;
	}

	@Override
	protected DirectoryReader newDirectoryReader() {
		return null;
	}

	@Override
	protected PartitionFunctionReader newPartitionFunctionReader() {
		return null;
	}

	@Override
	protected PartitionSchemeReader newPartitionSchemeReader() {
		return null;
	}

	@Override
	protected AssemblyReader newAssemblyReader() {
		return null;
	}

	@Override
	protected PublicDbLinkReader newPublicDbLinkReader() {
		return null;
	}

	@Override
	protected PublicSynonymReader newPublicSynonymReader() {
		return null;
	}

	@Override
	protected UserReader newUserReader() {
		return null;
	}

	@Override
	protected RoleReader newRoleReader() {
		return null;
	}

	@Override
	protected ObjectPrivilegeReader newObjectPrivilegeReader() {
		return null;
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return null;
	}

	@Override
	protected ColumnPrivilegeReader newColumnPrivilegeReader() {
		return null;
	}

	@Override
	protected UserPrivilegeReader newUserPrivilegeReader() {
		return null;
	}

	@Override
	protected RoleMemberReader newRoleMemberReader() {
		return null;
	}

	@Override
	protected RolePrivilegeReader newRolePrivilegeReader() {
		return null;
	}

	@Override
	protected SettingReader newSettingReader() {
		return null;
	}
}
