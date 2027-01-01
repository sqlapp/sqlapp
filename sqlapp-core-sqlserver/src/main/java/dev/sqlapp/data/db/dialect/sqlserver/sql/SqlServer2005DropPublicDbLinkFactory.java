/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PublicDbLink;

/** Linked-server-only removal, with explicit opt-in for deleting login mappings. */
public class SqlServer2005DropPublicDbLinkFactory extends SimpleSqlFactory<PublicDbLink, SqlServerSqlBuilder> {
	private boolean dropLogins;

	public boolean isDropLogins() { return dropLogins; }
	public void setDropLogins(boolean dropLogins) { this.dropLogins = dropLogins; }

	@Override
	public List<SqlOperation> createSql(PublicDbLink link) {
		SqlServerPrincipalNames.quote(link.getName(), "linked server name");
		if ("0".equals(link.getId()))
			throw new IllegalArgumentException("The local SQL Server cannot be dropped as a linked server");
		String kind = link.getSpecifics().get("is_linked");
		if (kind != null && !"true".equalsIgnoreCase(kind) && !"1".equals(kind))
			throw new IllegalArgumentException("Only linked servers are supported; legacy remote/local servers are excluded");
		String name = SqlServerDdlSupport.nchar(link.getName());
		String text = "IF EXISTS (SELECT 1 FROM sys.servers WHERE server_id > 0 AND is_linked=1 AND name=" + name
				+ ")\nBEGIN\nDECLARE @sqlapp_dropserver_result int;\nEXEC @sqlapp_dropserver_result = master.sys.sp_dropserver @server="
				+ name + (dropLogins ? ", @droplogins='droplogins'" : "")
				+ ";\nIF @sqlapp_dropserver_result <> 0 RAISERROR ('Linked server removal failed', 16, 1);\nEND\n"
				+ "ELSE RAISERROR ('Expected linked server was not found or is not visible', 16, 1);";
		// Keep return-status variables local when several generated drops share a batch.
		return List.of(new SqlOperation("EXEC (" + SqlServerDdlSupport.nchar(text) + ")", SqlType.DROP, link));
	}
}
