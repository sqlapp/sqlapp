/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.slowquery;

import dev.sqlapp.data.db.dialect.mysql.slowquery.MySqlSlowQueryReader;

/**
 * Reads the statement digests of MariaDB 10.5 and later. The performance schema
 * is off by default there, and the server has no {@code server_uuid}.
 */
public class MariadbSlowQueryReader extends MySqlSlowQueryReader {

	@Override
	protected String productName() {
		return "MariaDB";
	}

	/** The same parts as the identity of a single server in partition maintenance. */
	@Override
	protected String serverIdentifierSql() {
		return "CONCAT('mariadb-server:', @@hostname, ':', @@port, ':', @@server_id)";
	}
}
