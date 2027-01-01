package dev.sqlapp.data.db.dialect.mariadb.sql;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropPackageFactory;
import dev.sqlapp.data.schemas.Package;
public class MariadbDropPackageFactory extends AbstractDropPackageFactory<MySqlSqlBuilder> {
	@Override protected void addDropObject(Package object,MySqlSqlBuilder builder) {
		builder._add("DROP PACKAGE ");
		builder.name(object,true);
	}
}
