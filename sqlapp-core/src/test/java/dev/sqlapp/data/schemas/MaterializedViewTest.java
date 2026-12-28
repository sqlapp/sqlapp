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

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;

public class MaterializedViewTest extends AbstractDbObjectTest<MaterializedView> {
	@Test
	void rejectsAbbreviatedXmlElementsInsteadOfLosingObjects() {
		for (String name : new String[] { "mview", "mviews", "mviewLog", "mviewLogs" }) {
			assertThrows(javax.xml.stream.XMLStreamException.class,
					() -> new Schema().loadXml(new StringReader("<schema name=\"reports\"><" + name
							+ " name=\"totals\"/></schema>")), name);
		}
	}

	@Test
	void usesFullNamesInSchemaXmlAndObjectResolution() throws Exception {
		var schema = new Schema("reports");
		schema.getMaterializedViews().add(new MaterializedView("totals"));
		schema.getMaterializedViewLogs().add(new MaterializedViewLog("totals_log"));
		String xml = schema.asXml();
		assertTrue(xml.contains("<materializedViews>"), xml);
		assertTrue(xml.contains("<materializedView "), xml);
		assertTrue(xml.contains("<materializedViewLogs>"), xml);
		assertTrue(xml.contains("<materializedViewLog "), xml);
		Schema restored = SchemaUtils.readXml(new StringReader(xml));
		assertInstanceOf(MaterializedView.class, restored.getMaterializedViews().get("totals"));
		assertInstanceOf(MaterializedViewLog.class, restored.getMaterializedViewLogs().get("totals_log"));
		assertEquals("materializedView", DbObjects.MATERIALIZED_VIEW.getCamelCase());
		assertSame(DbObjects.MATERIALIZED_VIEW, DbObjects.getByName("materializedView"));
		assertSame(DbObjects.MATERIALIZED_VIEWS, DbObjects.getByName("materializedViews"));
		assertSame(DbObjects.MATERIALIZED_VIEW_LOG, DbObjects.getByName("materializedViewLog"));
		assertNull(DbObjects.getByName("mview"));
		assertEquals("materializedViews", SchemaObjectProperties.MATERIALIZED_VIEWS.getLabel());
		assertEquals("materializedViewLogs", SchemaObjectProperties.MATERIALIZED_VIEW_LOGS.getLabel());
	}

	@Test
	void retainsOwnerThroughXmlCloneAndDifference() throws Exception {
		var schema = new Schema("reports");
		var view = new MaterializedView("totals").setOwnerName("Report \"Owners\"");
		schema.getMaterializedViews().add(view);
		Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		assertEquals(view.getOwnerName(), restored.getMaterializedViews().get("totals").getOwnerName());
		var clone = (MaterializedView) view.clone();
		assertEquals(view.getOwnerName(), clone.getOwnerName());
		clone.setOwnerName("other");
		assertTrue(view.diff(clone).getChangedProperties().containsKey("ownerName"));
		assertNull(new MaterializedView("old").getOwnerName());
	}

	public static MaterializedView getMaterializedView(String tableName) {
		MaterializedView table = new MaterializedView(tableName);
		// テーブルスペース
		return table;
	}

	public static Column getColumn(String name, DataType types) {
		Column column = new Column(name);
		column.setDataType(types);
		return column;
	}

	@Override
	protected MaterializedView getObject() {
		MaterializedView table = getMaterializedView("MaterializedViewA");
		return table;
	}

	@Override
	protected TableXmlReaderHandler getHandler() {
		return getObject().getDbObjectXmlReaderHandler();
	}

	@Override
	protected void testDiffString(MaterializedView obj1, MaterializedView obj2) {
		obj2.setName("MaterializedViewB");
		DbObjectDifference diff = obj1.diff(obj2);
		this.testDiffString(diff);
	}

}
