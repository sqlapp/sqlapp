package dev.sqlapp.data.db.dialect.mariadb.sql;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropPackageBodyFactory;
import dev.sqlapp.data.schemas.PackageBody;
public class MariadbDropPackageBodyFactory extends AbstractDropPackageBodyFactory<MySqlSqlBuilder> {
	@Override protected void addDropObject(PackageBody object,MySqlSqlBuilder builder) {
		builder._add("DROP PACKAGE BODY ");
		builder.name(object,true);
	}
}
