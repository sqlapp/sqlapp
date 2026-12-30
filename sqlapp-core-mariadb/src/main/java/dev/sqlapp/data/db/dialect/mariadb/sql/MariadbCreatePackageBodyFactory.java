package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreatePackageBodyFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.State;

public class MariadbCreatePackageBodyFactory extends AbstractCreatePackageBodyFactory<MySqlSqlBuilder> {
	@Override protected void addCreateObject(PackageBody object, MySqlSqlBuilder builder) {
		builder._add(MariadbPackageDefinitions.complete(object,true,getDialect()));
	}
	@Override public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (difference.getState()!=State.Modified) return super.createDiffSql(difference);
		if (difference.toDifference().getChangedProperties(getDialect()).isEmpty()) return List.of();
		PackageBody before=difference.getOriginal(PackageBody.class), after=difference.getTarget(PackageBody.class);
		if (!java.util.Objects.equals(before.getName(),after.getName()) || !java.util.Objects.equals(before.getSchemaName(),after.getSchemaName()))
			throw new UnsupportedOperationException("Package rename/move requires an explicit migration");
		if (java.util.Objects.equals(before.getDefinition(),after.getDefinition())
				&& (!java.util.Objects.equals(before.getStatement(),after.getStatement()) || !java.util.Objects.equals(before.getRemarks(),after.getRemarks())))
			throw new IllegalArgumentException("Change package source/comments in the complete definition, not shadowed statement/remarks");
		List<SqlOperation> result=new ArrayList<>();
		result.add(createOperation(MariadbPackageDefinitions.replacing(MariadbPackageDefinitions.complete(after,true,getDialect())),SqlType.ALTER,before,after));
		return result;
	}
}
