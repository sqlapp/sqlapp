/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Test;

public class ReferenceColumnCollectionTest {
	@Test
	void bulkLookupsRefreshReferencedNamesAndUseTheSameMissingNamePolicy() {
		final ReferenceColumnCollection columns = new ReferenceColumnCollection();
		final Column column = new Column("OLD");
		final ReferenceColumn reference = new ReferenceColumn(column);
		columns.add(reference);
		assertSame(reference, columns.get("OLD"));
		column.setName("NEW");
		assertEquals(List.of(reference), columns.getAll("NEW"));
		assertEquals(List.of(reference), columns.getAll(List.of("NEW")));
		assertEquals(List.of(reference), columns.getAll((Collection<String>) List.of("NEW")));
		assertThrows(IllegalArgumentException.class, () -> columns.getAll("OLD"));
		assertThrows(IllegalArgumentException.class, () -> columns.getAll(List.of("OLD")));
		assertThrows(IllegalArgumentException.class, () -> columns.getAll((Collection<String>) List.of("OLD")));
		column.setName("LATEST");
		assertEquals(List.of(reference), columns.getAllPresent("NEW", "LATEST"));
		column.setName("FINAL");
		assertEquals(List.of(reference), columns.getAllPresent(List.of("LATEST", "FINAL")));
	}

	@Test
	void caseOnlyRenameDoesNotLeaveAnExactLookupUnderTheOldName() {
		final ReferenceColumnCollection columns = new ReferenceColumnCollection();
		final Column column = new Column("NAME");
		final ReferenceColumn reference = new ReferenceColumn(column);
		columns.add(reference);
		assertSame(reference, columns.get("NAME"));
		column.setName("name");
		assertNull(columns.get("NAME"));
		assertSame(reference, columns.get("name"));
		assertThrows(IllegalArgumentException.class, () -> columns.getAll("NAME"));
		assertTrue(columns.getAllPresent("NAME").isEmpty());
		assertTrue(columns.find("NAME").isEmpty());
		assertEquals(List.of(reference), columns.findIgnoreCase("NAME"));
		columns.setCaseSensitive(false);
		assertEquals(List.of(reference), columns.getAll("NAME"));
	}

	@Test
	public void testGetString() {
		ReferenceColumnCollection columns = new ReferenceColumnCollection();
		Column column1 = new Column("A");
		ReferenceColumn refColumn = new ReferenceColumn(column1);
		refColumn.setNullsOrder(NullsOrder.NullsLast);
		columns.add(refColumn);
		columns.add(new ReferenceColumn("B"));
		Column column2 = new Column("C");
		columns.add(new ReferenceColumn(column2));
		columns.add(new ReferenceColumn("D"));
		int i = 0;
		assertEquals(columns.get(i++).getName(), "A");
		assertEquals(columns.get(i++).getName(), "B");
		assertEquals(columns.get(i++).getName(), "C");
		assertEquals(columns.get(i++).getName(), "D");
		//
		i = 0;
		column1.setName("A1");
		i++;
		// columns.get(i++).setName("A1");
		columns.get(i++).setName("B1");
		columns.get(i++).setName("C1");
		columns.get(i++).setName("D1");
		i = 0;
		assertEquals(columns.get(i++).getName(), "A1");
		assertEquals(columns.get(i++).getName(), "B1");
		assertEquals(columns.get(i++).getName(), "C1");
		assertEquals(columns.get(i++).getName(), "D1");
	}

	@Test
	public void testType() {
		ReferenceColumnCollection columns = new ReferenceColumnCollection();
		assertEquals(ReferenceColumn.class, columns.getType());
	}
}
