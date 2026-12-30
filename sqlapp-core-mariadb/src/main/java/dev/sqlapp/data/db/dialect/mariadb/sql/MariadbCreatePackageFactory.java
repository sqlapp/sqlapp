package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreatePackageFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.State;

public class MariadbCreatePackageFactory extends AbstractCreatePackageFactory<MySqlSqlBuilder> {
	@Override protected void addCreateObject(Package object, MySqlSqlBuilder builder) {
		builder._add(MariadbPackageDefinitions.complete(object,false,getDialect()));
	}
	@Override public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (difference.getState()!=State.Modified) return super.createDiffSql(difference);
		if (difference.toDifference().getChangedProperties(getDialect()).isEmpty()) return List.of();
		Package before=difference.getOriginal(Package.class), after=difference.getTarget(Package.class);
		if (!java.util.Objects.equals(before.getName(),after.getName()) || !java.util.Objects.equals(before.getSchemaName(),after.getSchemaName()))
			throw new UnsupportedOperationException("Package rename/move requires an explicit migration");
		if (java.util.Objects.equals(before.getDefinition(),after.getDefinition())
				&& (!java.util.Objects.equals(before.getStatement(),after.getStatement()) || !java.util.Objects.equals(before.getRemarks(),after.getRemarks())))
			throw new IllegalArgumentException("Change package source/comments in the complete definition, not shadowed statement/remarks");
		List<SqlOperation> result=new ArrayList<>();
		if (before.getBody()!=null && after.getBody()==null)
			throw new IllegalArgumentException("Replacing a package specification removes its body; supply the target body explicitly");
		result.add(createOperation(MariadbPackageDefinitions.replacing(MariadbPackageDefinitions.complete(after,false,getDialect())),SqlType.ALTER,before,after));
		if (after.getBody()!=null) result.add(createOperation(MariadbPackageDefinitions.replacing(
				MariadbPackageDefinitions.complete(after.getBody(),true,getDialect())),SqlType.ALTER,before,after));
		return result;
	}
}
