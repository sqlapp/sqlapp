package dev.sqlapp.data.db.dialect.mariadb.metadata;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
public class MariadbSchema10_35Reader extends MariadbSchema10_27Reader {
	public MariadbSchema10_35Reader(Dialect dialect) { super(dialect); }
	@Override protected PackageReader newPackageReader() { return new MariadbPackageReader(getDialect()); }
	@Override protected PackageBodyReader newPackageBodyReader() { return new MariadbPackageBodyReader(getDialect()); }
}
