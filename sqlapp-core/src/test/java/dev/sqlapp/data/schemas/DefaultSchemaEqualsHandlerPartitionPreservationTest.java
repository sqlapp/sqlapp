/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

/**
 * Verifies that {@link DefaultSchemaEqualsHandler} preserves DB-side
 * partitioning and its supporting objects by default when omitted from the
 * target schema, and removes them only when {@code removePartitioning} is set.
 */
class DefaultSchemaEqualsHandlerPartitionPreservationTest {

	private static Catalog sqlServerLikeCatalog(final boolean partitioned) {
		final Catalog catalog = new Catalog("app");
		final Schema dbo = new Schema("dbo");
		catalog.getSchemas().add(dbo);

		final Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		orders.getColumns().add(new Column("order_date").setDataType(DataType.DATE).setNotNull(true));
		orders.getColumns().add(new Column("status").setDataType(DataType.VARCHAR).setLength(20));

		final UniqueConstraint pk = new UniqueConstraint("pk_orders", true, orders.getColumns().get("id"),
				orders.getColumns().get("order_date"));
		pk.setIndexType(IndexType.Clustered);
		orders.getConstraints().add(pk);

		final Index idx = new Index("ix_orders_status");
		idx.getColumns().add(orders.getColumns().get("status"));
		orders.getIndexes().add(idx);

		if (partitioned) {
			final PartitionFunction pf = new PartitionFunction("pf_orders");
			pf.setDataType(DataType.DATE);
			pf.setBoundaryValueOnRight(true);
			pf.addValues("'2026-01-01'");
			catalog.getPartitionFunctions().add(pf);

			final PartitionScheme ps = new PartitionScheme("ps_orders");
			ps.setPartitionFunctionName("pf_orders");
			ps.setTableSpaces("PRIMARY");
			catalog.getPartitionSchemes().add(ps);

			final Partitioning tablePart = new Partitioning();
			tablePart.setPartitionSchemeName("ps_orders");
			tablePart.getPartitioningColumns().add("order_date");
			tablePart.getPartitions().add(new Partition("1"));
			orders.setPartitioning(tablePart);
			orders.setTableSpaceName((String) null);

			pk.getSpecifics().put("FILE_GROUP_NAME", "ps_orders");

			final Partitioning idxPart = new Partitioning();
			idxPart.setPartitionSchemeName("ps_orders");
			idxPart.getPartitioningColumns().add("order_date");
			idx.setPartitioning(idxPart);
			idx.getSpecifics().put("FILE_GROUP_NAME", "ps_orders");
		} else {
			orders.setTableSpaceName("PRIMARY");
			pk.getSpecifics().put("FILE_GROUP_NAME", "PRIMARY");
			idx.getSpecifics().put("FILE_GROUP_NAME", "PRIMARY");
		}

		dbo.getTables().add(orders);
		return catalog;
	}

	@Test
	void preservesCatalogPartitioningObjectsByDefault() {
		final Catalog db = sqlServerLikeCatalog(true);
		final Catalog target = sqlServerLikeCatalog(false);
		final DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler();
		assertFalse(handler.isRemovePartitioning());

		final DbObjectDifference diff = db.diff(target, handler);
		assertEquals(State.Unchanged, diff.getState(), () -> diff.toString());
		assertTrue(diff.getChangedProperties().isEmpty(), () -> diff.toString());
	}

	@Test
	void dropsUnusedPartitionFunctionAndSchemeEvenWhenOtherTableIsPreserved() {
		final Catalog db = sqlServerLikeCatalog(true);
		final PartitionFunction unusedFn = new PartitionFunction("pf_unused");
		unusedFn.setDataType(DataType.DATE);
		db.getPartitionFunctions().add(unusedFn);
		final PartitionScheme unusedPs = new PartitionScheme("ps_unused");
		unusedPs.setPartitionFunctionName("pf_unused");
		db.getPartitionSchemes().add(unusedPs);

		final Catalog target = sqlServerLikeCatalog(false);
		final DbObjectDifference diff = db.diff(target, new DefaultSchemaEqualsHandler());
		final DbObjectDifferenceCollection fnDiffs = (DbObjectDifferenceCollection) diff.getChangedProperties()
				.get(SchemaObjectProperties.PARTITION_FUNCTIONS.getLabel());
		final DbObjectDifferenceCollection psDiffs = (DbObjectDifferenceCollection) diff.getChangedProperties()
				.get(SchemaObjectProperties.PARTITION_SCHEMES.getLabel());
		assertEquals(1, fnDiffs.getList(State.Deleted).size());
		assertEquals("pf_unused", ((PartitionFunction) fnDiffs.getList(State.Deleted).get(0).getOriginal()).getName());
		assertEquals(1, psDiffs.getList(State.Deleted).size());
		assertEquals("ps_unused", ((PartitionScheme) psDiffs.getList(State.Deleted).get(0).getOriginal()).getName());
	}

	@Test
	void dropsPartitionFunctionAndSchemeWhenTableIsDropped() {
		final Catalog db = sqlServerLikeCatalog(true);
		final Catalog target = sqlServerLikeCatalog(false);
		target.getSchemas().get("dbo").getTables().clear();

		final DbObjectDifference diff = db.diff(target, new DefaultSchemaEqualsHandler());
		final DbObjectDifferenceCollection fnDiffs = (DbObjectDifferenceCollection) diff.getChangedProperties()
				.get(SchemaObjectProperties.PARTITION_FUNCTIONS.getLabel());
		final DbObjectDifferenceCollection psDiffs = (DbObjectDifferenceCollection) diff.getChangedProperties()
				.get(SchemaObjectProperties.PARTITION_SCHEMES.getLabel());
		assertEquals(1, fnDiffs.getList(State.Deleted).size());
		assertEquals("pf_orders", ((PartitionFunction) fnDiffs.getList(State.Deleted).get(0).getOriginal()).getName());
		assertEquals(1, psDiffs.getList(State.Deleted).size());
		assertEquals("ps_orders", ((PartitionScheme) psDiffs.getList(State.Deleted).get(0).getOriginal()).getName());
	}

	@Test
	void reportsDiffWhenRemovePartitioningIsEnabled() {
		final Catalog db = sqlServerLikeCatalog(true);
		final Catalog target = sqlServerLikeCatalog(false);

		final DbObjectDifference diff = db.diff(target, new DefaultSchemaEqualsHandler().setRemovePartitioning(true));
		assertEquals(State.Modified, diff.getState());
		assertTrue(diff.getChangedProperties().containsKey(SchemaObjectProperties.PARTITION_FUNCTIONS.getLabel()));
		assertTrue(diff.getChangedProperties().containsKey(SchemaObjectProperties.PARTITION_SCHEMES.getLabel()));
		assertTrue(diff.getChangedProperties().containsKey(SchemaObjectProperties.SCHEMAS.getLabel()));
	}

	@Test
	void preservesPostgresPartitionBySpecificByDefault() {
		final Table db = new Table("events");
		db.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		db.toPartitioning().getPartitioning().setPartitioningType(PartitioningType.Range);
		db.getPartitioning().getPartitioningColumns().add("id");
		db.getSpecifics().put("postgres.partitionBy", "RANGE (id)");

		final Table target = new Table("events");
		target.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));

		final DbObjectDifference defaultDiff = db.diff(target, new DefaultSchemaEqualsHandler());
		assertEquals(State.Unchanged, defaultDiff.getState(), () -> defaultDiff.toString());

		final DbObjectDifference removeDiff = db.diff(target,
				new DefaultSchemaEqualsHandler().setRemovePartitioning(true));
		assertEquals(State.Modified, removeDiff.getState());
		assertTrue(removeDiff.getChangedProperties().containsKey(SchemaObjectProperties.PARTITIONING.getLabel()));
		assertTrue(removeDiff.getChangedProperties().containsKey(SchemaProperties.SPECIFICS.getLabel()));
	}

	@Test
	void stillDetectsNonPartitionSpecificChangesOnPreservedTable() {
		final Table db = new Table("events");
		db.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		db.toPartitioning().getPartitioning().setPartitioningType(PartitioningType.Range);
		db.getPartitioning().getPartitioningColumns().add("id");
		db.getSpecifics().put("postgres.partitionBy", "RANGE (id)");
		db.getSpecifics().put("oids", "true");

		final Table target = new Table("events");
		target.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		target.getSpecifics().put("oids", "false");

		final DbObjectDifference diff = db.diff(target, new DefaultSchemaEqualsHandler());
		assertEquals(State.Modified, diff.getState());
		assertTrue(diff.getChangedProperties().containsKey(SchemaProperties.SPECIFICS.getLabel()));
	}
}
