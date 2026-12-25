/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.io.Serializable;

import dev.sqlapp.data.AbstractDto;
import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.EnumConverter;
import dev.sqlapp.data.db.datatype.BitStringJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.datatype.DbDataTypeCollection;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.JavaTimeJdbcTypeHandler;
import dev.sqlapp.data.db.datatype.StandardIntervalJdbcTypeHandler;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.resolver.VersionResolver;
import dev.sqlapp.data.db.dialect.util.StringHolder;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.db.metadata.SqlNodeCache;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.TableOptions;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertDuplicateRowSelector;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationCheckpoint;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationRepairOption;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationRetryOption;
import dev.sqlapp.jdbc.bulk.migration.ChunkedBulkMigrationOption;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.GeneratedKeyInfo;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.node.Node;
import dev.sqlapp.thread.ThreadContext;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.DiffStringBuilder;
import dev.sqlapp.util.HashCodeBuilder;
import dev.sqlapp.util.SeparatedStringBuilder;
import dev.sqlapp.util.ToStringBuilder;
import dev.sqlapp.util.file.FixedByteLengthFileSetting;
import dev.sqlapp.util.iterator.AbstractObjectIterator;

import org.junit.jupiter.api.Test;

/**
 * The Schema model and runtime/dialect/builder types are not Java-serializable;
 * Schema XML is the persistence format and clone() the copy mechanism.
 */
class SchemaModelSerializationTest {

	@Test
	void schemaModelTypesAreNotSerializable() {
		for (final Class<?> type : new Class<?>[] { DbCommonObject.class, Catalog.class, Schema.class, Table.class,
				Column.class, Index.class, Row.class, RowCollection.class, ColumnCollection.class,
				ColumnPrivilegeCollection.class, DbInfo.class, DbInfoEntry.class, ProductVersionInfo.class,
				TypeStructure.class, AbstractDifference.class }) {
			assertFalse(Serializable.class.isAssignableFrom(type), type.getName());
		}
	}

	@Test
	void dialectRuntimeBuilderAndIteratorTypesAreNotSerializable() {
		for (final Class<?> type : new Class<?>[] { Dialect.class, VersionResolver.class, StringHolder.class,
				DbDataType.class, DbDataTypeCollection.class, BitStringJdbcTypeHandler.class,
				DefaultJdbcTypeHandler.class, JavaTimeJdbcTypeHandler.class, StandardIntervalJdbcTypeHandler.class,
				ReaderOptions.class, SqlNodeCache.class, SqlOperation.class, TableOptions.class, AbstractDto.class,
				ParameterDefinition.class, ParametersContext.class, Converter.class, Converters.class,
				EnumConverter.class, BulkOption.class, BulkUpsertOption.class, BulkUpsertDuplicateRowSelector.class,
				BulkMigrationCheckpoint.class, BulkMigrationRepairOption.class, BulkMigrationRetryOption.class,
				ChunkedBulkMigrationOption.class, BindParameter.class, GeneratedKeyInfo.class,
				SqlParameterCollection.class, Node.class, ThreadContext.class, AbstractSqlBuilder.class,
				DiffStringBuilder.class, HashCodeBuilder.class, SeparatedStringBuilder.class, ToStringBuilder.class,
				FixedByteLengthFileSetting.class, FixedByteLengthFileSetting.FixedByteLengthFieldSetting.class,
				AbstractObjectIterator.class }) {
			assertFalse(Serializable.class.isAssignableFrom(type), type.getName());
		}
	}

	@Test
	void writingATableFailsInsteadOfProducingAStream() throws Exception {
		final Table table = new Table("T");
		table.getColumns().add(new Column("C"));
		try (var output = new ObjectOutputStream(new ByteArrayOutputStream())) {
			assertThrows(NotSerializableException.class, () -> output.writeObject(table));
		}
	}
}
