package dev.sqlapp.data.db.dialect.mysql.sql;

/** The server rejects nonempty or missing general tablespaces. */
public class MySqlDropTableSpaceFactory extends MySqlCreateTableSpaceFactory {
	@Override protected boolean isCreate() { return false; }
}
