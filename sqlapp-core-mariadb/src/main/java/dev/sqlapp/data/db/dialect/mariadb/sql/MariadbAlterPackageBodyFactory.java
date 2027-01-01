package dev.sqlapp.data.db.dialect.mariadb.sql;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PackageBody;
/** Native replacement; specification replacement is followed by its attached body. */
public class MariadbAlterPackageBodyFactory extends MariadbCreatePackageBodyFactory {
	@Override public List<SqlOperation> createSql(PackageBody object) {
		List<SqlOperation> result=new ArrayList<>();
		result.add(createOperation(MariadbPackageDefinitions.replacing(MariadbPackageDefinitions.complete(object,true,getDialect())),SqlType.ALTER,object,object));
		return result;
	}
}
