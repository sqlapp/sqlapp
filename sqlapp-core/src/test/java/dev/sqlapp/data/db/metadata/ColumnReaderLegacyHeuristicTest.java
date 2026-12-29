/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeStructure;

class ColumnReaderLegacyHeuristicTest {

	@Test
	void doGetAllAfterPreservesProvedBindingsWhileKeepingLegacyClassificationForUnboundColumns() {
		final Dialect dialect = new Dialect(() -> null) {
			private static final long serialVersionUID = 1L;
		};
		final DomainReader domainReader = new DomainReader(dialect) {
			@Override
			public List<Domain> getAllFull(Connection connection) {
				final Domain d = new Domain("SHARED_NAME").setCatalogName("cat").setSchemaName("s");
				return List.of(d);
			}

			@Override
			protected List<Domain> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo pvi) {
				return List.of();
			}
		};
		final TypeReader typeReader = new TypeReader(dialect) {
			@Override
			public List<Type> getAllFull(Connection connection) {
				final Type t = new Type("ONLY_TYPE").setCatalogName("cat").setSchemaName("s");
				return List.of(t);
			}

			@Override
			protected List<Type> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo pvi) {
				return List.of();
			}

			@Override
			protected TypeColumnReader newColumnFactory() {
				return null;
			}
		};
		final SchemaReader schemaReader = new dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcSchemaReader(dialect) {
			@Override
			protected DomainReader newDomainReader() {
				return domainReader;
			}

			@Override
			protected TypeReader newTypeReader() {
				return typeReader;
			}
		};
		final TableReader tableReader = new dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcTableReader(dialect);
		tableReader.setParent(schemaReader);
		final ColumnReader colReader = new ColumnReader(dialect) {
			@Override
			protected List<Column> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo pvi) {
				return List.of();
			}
		};
		colReader.setParent(tableReader);

		// Proved TYPE binding whose native spelling happens to match a Domain name must NOT be overwritten to DOMAIN
		final Column provedType = new Column("c1").setCatalogName("cat").setSchemaName("s").setDataType(DataType.OTHER)
				.setDataTypeName("shared_name").setTypeStructure(TypeStructure.namedType("shared_name"));
		// Legacy native-only columns retain existing heuristic classification
		final Column legacyDomain = new Column("c2").setCatalogName("cat").setSchemaName("s")
				.setDataType(DataType.OTHER).setDataTypeName("shared_name");
		final Column legacyStruct = new Column("c3").setCatalogName("cat").setSchemaName("s")
				.setDataType(DataType.OTHER).setDataTypeName("only_type");

		colReader.doGetAllAfter(null, List.of(provedType, legacyDomain, legacyStruct));

		assertEquals(DataType.OTHER, provedType.getDataType(),
				"Proved TYPE binding must not be reclassified as DOMAIN");
		assertEquals(TypeStructure.namedType("shared_name"), provedType.getTypeStructure());
		assertEquals(DataType.DOMAIN, legacyDomain.getDataType());
		assertNull(legacyDomain.getDomainName(), "Legacy heuristic must not invent a typed Domain binding");
		assertEquals(DataType.STRUCT, legacyStruct.getDataType());
		assertNull(legacyStruct.getTypeStructure(), "Legacy heuristic must not invent a typed TYPE binding");
	}
}
