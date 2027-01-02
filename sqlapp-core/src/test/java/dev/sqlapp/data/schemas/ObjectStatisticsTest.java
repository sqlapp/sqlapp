/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.time.LocalDateTime;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ObjectStatisticsTest {
	@Test
	void typedValuesSurviveXmlAndClone() throws Exception {
		Table table = new Table("T");
		table.getColumns().add(new Column("A"));
		Index index = new Index("I", table.getColumns().get("A"));
		table.getIndexes().add(index);
		LocalDateTime time = LocalDateTime.of(2027, 1, 2, 3, 4, 5);
		table.getStatistics().setRowCount(5_000_000_000L).setIndexBytes(7L).setLobBytes(11L).setAllocatedBytes(1024L)
				.setFragmentationPercent(24.5).setCollectedAt(time).put("custom", "x");
		index.getStatistics().setDataBytes(8192L).setFragmentationPercent(42.25);
		for (Table copy : new Table[] { SchemaUtils.readXml(new StringReader(table.asXml())), table.clone() }) {
			assertEquals(5_000_000_000L, copy.getStatistics().getRowCount());
			assertEquals(7L, copy.getStatistics().getIndexBytes());
			assertEquals(11L, copy.getStatistics().getLobBytes());
			assertEquals(1024L, copy.getStatistics().getAllocatedBytes());
			assertEquals(24.5, copy.getStatistics().getFragmentationPercent());
			assertEquals(time, copy.getStatistics().getCollectedAt());
			assertEquals("x", copy.getStatistics().get("custom"));
			assertEquals(8192L, copy.getIndexes().get("I").getStatistics().getDataBytes());
			assertEquals(42.25, copy.getIndexes().get("I").getStatistics().getFragmentationPercent());
			assertNull(copy.getIndexes().get("I").getStatistics().getRowCount());
		}
		Table clone = table.clone();
		clone.getStatistics().setRowCount(null);
		assertNull(clone.getStatistics().getRowCount());
		assertEquals(5_000_000_000L, table.getStatistics().getRowCount());
	}

	@Test
	void plainDbInfoIsCopiedAndDataBytesAreDerived() {
		DbInfo values = new DbInfo();
		values.put("ROWS", 10);
		values.put("AVG_ROW_LENGTH", 20);
		Table table = new Table("T").setStatistics(values);
		assertEquals(10L, table.getStatistics().getRowCount());
		assertEquals(200L, table.getStatistics().getDataBytes());
		table.setStatistics(Map.of("DATA_LENGTH", 300));
		assertEquals(300L, table.getStatistics().getDataBytes());
		table.setStatistics((DbInfo) null);
		assertTrue(table.getStatistics().isEmpty());
	}

	@Test
	void totalsUsePartitionsOnlyWhenTheTableHasNoRows() {
		Table table = new Table("T");
		assertNull(ObjectStatistics.totalRowCount(table));
		table.toPartitioning();
		for (String name : new String[] { "P1", "P2" }) {
			Partition partition = new Partition(name);
			partition.getStatistics().setRowCount(3L).setDataBytes(100L);
			table.getPartitioning().getPartitions().add(partition);
		}
		assertEquals(6L, ObjectStatistics.totalRowCount(table));
		assertEquals(200L, ObjectStatistics.totalDataBytes(table));
		table.getStatistics().setRowCount(9L);
		assertEquals(9L, ObjectStatistics.totalRowCount(table));
	}

	@Test
	void statisticsDoNotAffectTheDefaultComparison() {
		Table table = new Table("T");
		Table other = table.clone();
		other.getStatistics().setRowCount(1L);
		assertTrue(table.equals(other, new DefaultSchemaEqualsHandler()));
	}
}
