/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class TransferCreationFollowupTest {
	@Test void acceptsOnlyAttachedAlterObjectsAndNeverOtherTables() {
		var table=new Table("new_table");
		var check=table.getConstraints().addCheckConstraint("positive", "id>0");
		assertTrue(TransferSchemaPreparation.creationFollowup(new SqlOperation("ALTER ...",SqlType.ALTER,table),table));
		assertTrue(TransferSchemaPreparation.creationFollowup(new SqlOperation("ALTER ...",SqlType.ALTER,null,check),table));
		assertFalse(TransferSchemaPreparation.creationFollowup(new SqlOperation("ALTER ...",SqlType.ALTER,new Table("new_table")),table));
		assertFalse(TransferSchemaPreparation.creationFollowup(new SqlOperation("ALTER ...",SqlType.ALTER),table));
		assertFalse(TransferSchemaPreparation.creationFollowup(new SqlOperation("DROP ...",SqlType.DROP,table),table));
		assertFalse(TransferSchemaPreparation.creationFollowup(new SqlOperation("ALTER ...",SqlType.ALTER,table,new Table("other")),table));
	}
}
