package dev.sqlapp.data.db.dialect.drsum.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class DrSumCommonEnforcementValidationTest {
	@Test
	void dedicatedKeyAdditionCannotIgnoreCommonEnforcement() {
		var registry = dev.sqlapp.data.db.dialect.drsum.DialectHolder.defaultDialect.createSqlFactoryRegistry();
		Table table = new Table("items");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		UniqueConstraint key = new UniqueConstraint("uq", false);
		key.addColumn("id");
		table.getConstraints().add(key);
		SqlFactory<UniqueConstraint> factory = registry.getSqlFactory(key, SqlType.CREATE);
		key.setEnforced(false);
		assertThrows(UnsupportedOperationException.class, () -> factory.createSql(key));
		key.setEnforced(null);
		assertTrue(factory.createSql(key).getFirst().getSqlText().contains("UNIQUE"));
	}
}
