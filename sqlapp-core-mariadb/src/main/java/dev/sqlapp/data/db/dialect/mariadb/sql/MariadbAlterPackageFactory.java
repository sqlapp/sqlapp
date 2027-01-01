package dev.sqlapp.data.db.dialect.mariadb.sql;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Package;
/** Native replacement; specification replacement is followed by its attached body. */
public class MariadbAlterPackageFactory extends MariadbCreatePackageFactory {
	@Override public List<SqlOperation> createSql(Package object) {
		List<SqlOperation> result=new ArrayList<>();
		result.add(createOperation(MariadbPackageDefinitions.replacing(MariadbPackageDefinitions.complete(object,false,getDialect())),SqlType.ALTER,object,object));
		if(object.getBody()!=null) result.add(createOperation(MariadbPackageDefinitions.replacing(MariadbPackageDefinitions.complete(object.getBody(),true,getDialect())),SqlType.ALTER,object,object));
		return result;
	}
}
