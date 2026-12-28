/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.spanner.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Synonym;

class SpannerObjectDifferenceTest {

	@Test
	void routesAddedAndDeletedObjectsToNativeFactories() {
		final var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		for (final DbObject<?> object : new DbObject<?>[] {
				new Schema("Sales").setDialect(DialectHolder.defaultDialect),
				new Sequence("OrderSeq").setSchemaName("Sales").setDialect(DialectHolder.defaultDialect),
				new Synonym("LegacyOrders").setSchemaName("Sales").setObjectName("Orders")
						.setDialect(DialectHolder.defaultDialect) }) {
			final var added = new DbObjectDifference(null, object, new EqualsHandler());
			assertEquals(registry.createSql(object, SqlType.CREATE).getFirst().getSqlText(),
					registry.createSql(added).getFirst().getSqlText());
			final var deleted = added.reverse();
			assertEquals(1, registry.createSql(deleted).size());
			assertEquals(registry.createSql(object, SqlType.DROP).getFirst().getSqlText(),
					registry.createSql(deleted).getFirst().getSqlText());
		}
	}
}
