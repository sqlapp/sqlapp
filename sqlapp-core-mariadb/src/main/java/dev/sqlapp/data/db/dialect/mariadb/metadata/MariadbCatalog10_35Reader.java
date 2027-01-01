package dev.sqlapp.data.db.dialect.mariadb.metadata;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
/** Package metadata from 10.3.5; older readers remain unchanged. */
public class MariadbCatalog10_35Reader extends MariadbCatalog10_27Reader {
	public MariadbCatalog10_35Reader(Dialect dialect) { super(dialect); }
	@Override protected SchemaReader newSchemaReader() { return new MariadbSchema10_35Reader(getDialect()); }
}
