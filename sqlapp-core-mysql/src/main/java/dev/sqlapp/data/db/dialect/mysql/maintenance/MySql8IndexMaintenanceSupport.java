/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.maintenance;

/** MySQL 8.0+ renamed the InnoDB dictionary catalog. */
public class MySql8IndexMaintenanceSupport extends MySqlIndexMaintenanceSupport {
	@Override
	protected String tableCatalog() {
		return "information_schema.INNODB_TABLES";
	}
}
