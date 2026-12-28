/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.metadata.MetadataReaderUtils;
import dev.sqlapp.data.schemas.Assembly;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

public class MetadataReaderUtilsTest {
	Dialect dialect = DialectResolver.getInstance().getDialect("oracle", 11, 0);

	@Test
	public void testGetMetaClass() {

		System.out.println(MetadataReaderUtils.getTypeParameterClass(dialect.getCatalogReader().getClass()));
		System.out.println(MetadataReaderUtils.getMetaClass(dialect.getCatalogReader().getClass()));
		assertEquals(Catalog.class, MetadataReaderUtils.getMetaClass(dialect.getCatalogReader().getClass()));
		assertEquals(Schema.class,
				MetadataReaderUtils.getMetaClass(dialect.getCatalogReader().getSchemaReader().getClass()));
		assertEquals(Table.class, MetadataReaderUtils
				.getMetaClass(dialect.getCatalogReader().getSchemaReader().getTableReader().getClass()));
		assertEquals(View.class, MetadataReaderUtils
				.getMetaClass(dialect.getCatalogReader().getSchemaReader().getViewReader().getClass()));
		assertEquals(MaterializedView.class, MetadataReaderUtils
				.getMetaClass(dialect.getCatalogReader().getSchemaReader().getMaterializedViewReader().getClass()));
	}

	@Test
	public void testOracleGetTypes() {
		Dialect dialect = DialectResolver.getInstance().getDialect("oracle", 11, 0);
		Set<Class<?>> types = MetadataReaderUtils.supportedSchemaTypes(dialect.getCatalogReader());
		System.out.println(types);
		assertTrue(types.contains(MaterializedView.class));
		assertTrue(types.contains(View.class));
		assertTrue(types.contains(Package.class));
		assertTrue(types.contains(PackageBody.class));
		assertTrue(types.contains(Sequence.class));
		assertFalse(types.contains(Assembly.class));
		assertTrue(types.contains(ForeignKeyConstraint.class));
	}
}
