/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-informix.
 */
package dev.sqlapp.data.db.dialect.informix.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;

/** Informix JDBC catalog reader. */
public class InformixCatalogReader extends JdbcCatalogReader {
	public InformixCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected dev.sqlapp.data.db.metadata.ObjectPrivilegeReader newObjectPrivilegeReader() {
		return new InformixObjectPrivilegeReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.ColumnPrivilegeReader newColumnPrivilegeReader() {
		return new InformixColumnPrivilegeReader(getDialect());
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new InformixSchemaReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.TableSpaceReader newTableSpaceReader() {
		return new InformixTableSpaceReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.SettingReader newSettingReader() {
		return new InformixSettingReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.UserReader newUserReader() {
		return new InformixUserReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.RoleReader newRoleReader() {
		return new InformixRoleReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.RoleMemberReader newRoleMemberReader() {
		return new InformixRoleMemberReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return new InformixRoutinePrivilegeReader(getDialect());
	}
}
