/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.*;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;

public class CockroachCatalogReader extends CatalogReader {
	public CockroachCatalogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new CockroachSchemaReader(getDialect());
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
		return new CockroachUserReader(getDialect());
	}

	@Override
	protected RoleReader newRoleReader() {
		return new CockroachRoleReader(getDialect());
	}

	@Override
	protected ObjectPrivilegeReader newObjectPrivilegeReader() {
		return new CockroachObjectPrivilegeReader(getDialect());
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return new CockroachRoutinePrivilegeReader(getDialect());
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
		return new CockroachRoleMemberReader(getDialect());
	}

	@Override
	protected RolePrivilegeReader newRolePrivilegeReader() {
		return null;
	}

	@Override
	protected SettingReader newSettingReader() {
		return new CockroachSettingReader(getDialect());
	}

	@Override
	protected List<Catalog> doGetAll(Connection c, ParametersContext context, ProductVersionInfo version) {
		try {
			String name = c.getCatalog();
			if (!CockroachMetadata.matches(context, "catalogName", name))
				return List.of();
			var catalog = new Catalog(name);
			var regions = new ArrayList<String>();
			try (var sql = c.createStatement();
					var rows = sql.executeQuery("SHOW REGIONS FROM DATABASE " + CockroachMetadata.quote(name))) {
				while (rows.next()) {
					String region = rows.getString("region");
					regions.add(region);
					if (rows.getBoolean("primary"))
						catalog.getSpecifics().put("COCKROACH_PRIMARY_REGION", region);
					if (rows.getBoolean("secondary"))
						catalog.getSpecifics().put("COCKROACH_SECONDARY_REGION", region);
				}
			}
			if (!regions.isEmpty()) {
				Collections.sort(regions);
				catalog.getSpecifics().put("COCKROACH_REGIONS", dev.sqlapp.util.JsonUtils.toJsonString(regions));
				try (var sql = c.createStatement();
						var rows = sql
								.executeQuery("SHOW SURVIVAL GOAL FROM DATABASE " + CockroachMetadata.quote(name))) {
					if (!rows.next())
						throw new SQLException("Missing CockroachDB survival goal");
					catalog.getSpecifics().put("COCKROACH_SURVIVAL_GOAL",
							rows.getString("survival_goal").toUpperCase(Locale.ROOT));
				}
			}
			return List.of(catalog);
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}
}
