/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;

class DomainLengthXmlTest {
	@Test
	void retainsSourceSizesForDomainsAndArrayDomains() throws Exception {
		for (DataType dataType : List.of(DataType.BLOB, DataType.CLOB, DataType.NCLOB, DataType.DECIMALFLOAT,
				DataType.DATALINK)) {
			Domain domain = new Domain("D").setDataType(dataType).setLength(34L);
			domain.setArrayDimension(1).setArrayDimensionUpperBound(17);
			Domain restored = SchemaUtils.readXml(new StringReader(domain.asXml()));
			assertEquals(34L, restored.getLength(), dataType.toString());
			assertEquals(17, restored.getArrayDimensionUpperBound());
			assertEquals(34L, domain.clone().getLength());
		}
	}

	@Test
	void readsXmlWrittenWithTheRemovedOctetLength() throws Exception {
		Table table = new Table("T");
		table.getColumns().add(new Column("C").setDataType(DataType.NVARCHAR).setLength(34L));
		String xml = table.asXml();
		String old = xml.replace("length=\"34\"", "length=\"34\" octetLength=\"68\"");
		assertNotEquals(xml, old);
		Table restored = SchemaUtils.readXml(new StringReader(old));
		assertEquals(34L, restored.getColumns().get("C").getLength());
		assertEquals(xml, restored.asXml());
	}

	@Test
	void preservesOldXmlWithoutSizeAndAvoidsDuplicateAttributes() throws Exception {
		Domain original = new Domain("D").setDataType(DataType.CLOB);
		Domain restored = SchemaUtils.readXml(new StringReader(original.asXml()));
		assertNull(restored.getLength());
		Domain decimal = new Domain("N").setDataType(DataType.DECIMAL).setLength(12L).setScale(2);
		Domain roundTrip = SchemaUtils.readXml(new StringReader(decimal.asXml()));
		assertEquals(12L, roundTrip.getLength());
		assertEquals(2, roundTrip.getScale());
	}
}
