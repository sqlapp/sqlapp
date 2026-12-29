/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class EnumLabelOrderTest {

	@Test
	void columnAndDomainOrderParticipatesInEqualityAndDiff() {
		checkOrder(new Column("STATUS").setDataType(DataType.ENUM));
		checkOrder(new Domain("STATUS").setDataType(DataType.ENUM));
		checkOrder(new Column("FLAGS").setDataType(DataType.SET));
	}

	private <T extends AbstractColumn<T>> void checkOrder(T original) {
		original.getValues().addAll(List.of("ready", "it's,done", "完了"));
		T reordered = original.clone();
		reordered.getValues().clear();
		reordered.getValues().addAll(List.of("完了", "it's,done", "ready"));
		assertEquals(List.of("ready", "it's,done", "完了"), List.copyOf(original.getValues()));
		assertNotEquals(original, reordered);
		assertFalse(original.equals(reordered, new DefaultSchemaEqualsHandler()));
		assertEquals(Set.of("values"), original.diff(reordered).getChangedProperties().keySet());
		assertEquals(Set.of("values"), reordered.diff(original).getChangedProperties().keySet());
		assertTrue(original.diff(original.clone()).getChangedProperties().isEmpty());
		assertTrue(original.equals(reordered, new EqualsHandler().setValueEqualsPredicate(
				(name, equal, left, right, a, b) -> "values".equals(name) || equal)));
	}

	@Test
	void xmlAndClonePreserveColumnAndDomainOrder() throws Exception {
		Schema schema = new Schema("APP");
		Domain domain = new Domain("STATUS").setDataType(DataType.ENUM);
		domain.getValues().addAll(List.of("", "it's,done", "完了"));
		schema.getDomains().add(domain);
		Table table = new Table("T");
		schema.getTables().add(table);
		Column column = new Column("STATUS").setDataType(DataType.ENUM);
		column.getValues().addAll(domain.getValues());
		table.getColumns().add(column);
		StringWriter writer = new StringWriter();
		schema.writeXml(writer);
		Schema restored = new Schema();
		restored.loadXml(new StringReader(writer.toString()));
		assertEquals(List.copyOf(domain.getValues()), List.copyOf(restored.getDomains().get("STATUS").getValues()));
		assertEquals(List.copyOf(column.getValues()),
				List.copyOf(restored.getTables().get("T").getColumns().get("STATUS").getValues()));
		assertEquals(schema, restored);
	}
}
