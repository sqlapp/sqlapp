package dev.sqlapp.data.db.dialect.mariadb.sql;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
/** Package factories are enabled only on the 10.3.5+ branch. */
public class Mariadb10_35SqlFactoryRegistry extends MariadbSqlFactoryRegistry {
	public Mariadb10_35SqlFactoryRegistry(Dialect dialect) { super(dialect); }
	@Override protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Package.class,SqlType.CREATE,MariadbCreatePackageFactory.class);
		registerSqlFactory(Package.class,SqlType.ALTER,MariadbAlterPackageFactory.class);
		registerSqlFactory(Package.class,SqlType.DROP,MariadbDropPackageFactory.class);
		registerSqlFactory(PackageBody.class,SqlType.CREATE,MariadbCreatePackageBodyFactory.class);
		registerSqlFactory(PackageBody.class,SqlType.ALTER,MariadbAlterPackageBodyFactory.class);
		registerSqlFactory(PackageBody.class,SqlType.DROP,MariadbDropPackageBodyFactory.class);
	}
}
