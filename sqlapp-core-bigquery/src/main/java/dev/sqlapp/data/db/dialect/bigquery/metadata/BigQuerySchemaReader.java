/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ConstantReader;
import dev.sqlapp.data.db.metadata.DbLinkReader;
import dev.sqlapp.data.db.metadata.DimensionReader;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.db.metadata.EventReader;
import dev.sqlapp.data.db.metadata.ExternalTableReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.MaskReader;
import dev.sqlapp.data.db.metadata.MaterializedViewLogReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.db.metadata.OperatorClassReader;
import dev.sqlapp.data.db.metadata.OperatorReader;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.RuleReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.db.metadata.TableLinkReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.db.metadata.TypeBodyReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.db.metadata.XmlSchemaReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery Schema (Dataset) metadata reader.
 */
public class BigQuerySchemaReader extends SchemaReader {

	protected BigQuerySchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Schema> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Schema> result = list();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> requestedSchemas = BigQueryMetadataSupport.extractStrings(context, "schemaName");
			if (requestedSchemas.isEmpty() && !CommonUtils.isEmpty(getSchemaName())) {
				requestedSchemas.add(getSchemaName());
			}
			final DatabaseMetaData meta = connection.getMetaData();
			try (ResultSet rs = meta.getSchemas(catalogName, null)) {
				while (rs.next()) {
					final String name = rs.getString("TABLE_SCHEM");
					if (CommonUtils.isEmpty(name)) {
						continue;
					}
					if (!requestedSchemas.isEmpty() && !requestedSchemas.contains(name)) {
						continue;
					}
					final Schema schema = new Schema(name);
					final String cat = rs.getString("TABLE_CATALOG");
					schema.setCatalogName(CommonUtils.isEmpty(cat) ? catalogName : cat);
					result.add(schema);
				}
			}
			readDescriptions(connection, catalogName, result);
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery datasets", e);
		}
		return result;
	}

	/**
	 * {@code SCHEMATA_OPTIONS} has the datasets of one location only, the location
	 * of the connection. A missing permission must not prevent reading the tables.
	 */
	private void readDescriptions(final Connection connection, final String catalogName, final List<Schema> schemas) {
		if (schemas.isEmpty()) {
			return;
		}
		final String view = (CommonUtils.isEmpty(catalogName) ? ""
				: BigQueryMetadataSupport.quoteIdentifier(catalogName) + ".") + "INFORMATION_SCHEMA.SCHEMATA_OPTIONS";
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT schema_name, option_value FROM " + view + " WHERE option_name = 'description'")) {
			while (rs.next()) {
				final String name = rs.getString(1);
				final String description = BigQueryMetadataSupport.unquoteOptionString(rs.getString(2));
				schemas.stream().filter(schema -> schema.getName().equals(name))
						.forEach(schema -> schema.setRemarks(description));
			}
		} catch (SQLException e) {
			logger.warn("Cannot read the descriptions of the BigQuery datasets; they are left empty", e);
		}
	}

	@Override
	protected void setSchemaBefore(final Connection connection, final Schema schema) {
	}

	@Override
	protected TableReader newTableReader() {
		return new BigQueryTableReader(getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new BigQueryViewReader(getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return new BigQueryMaterializedViewReader(getDialect());
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new BigQueryFunctionReader(getDialect());
	}

	@Override
	protected ProcedureReader newProcedureReader() {
		return new BigQueryProcedureReader(getDialect());
	}

	@Override
	protected SequenceReader newSequenceReader() {
		return null;
	}

	@Override
	protected DbLinkReader newDbLinkReader() {
		return null;
	}

	@Override
	protected DomainReader newDomainReader() {
		return null;
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return null;
	}

	@Override
	protected TableLinkReader newTableLinkReader() {
		return null;
	}

	@Override
	protected RuleReader newRuleReader() {
		return null;
	}

	@Override
	protected PackageReader newPackageReader() {
		return null;
	}

	@Override
	protected PackageBodyReader newPackageBodyReader() {
		return null;
	}

	@Override
	protected ConstantReader newConstantReader() {
		return null;
	}

	@Override
	protected TriggerReader newTriggerReader() {
		return null;
	}

	@Override
	protected TypeReader newTypeReader() {
		return null;
	}

	@Override
	protected TypeBodyReader newTypeBodyReader() {
		return null;
	}

	@Override
	protected XmlSchemaReader newXmlSchemaReader() {
		return null;
	}

	@Override
	protected OperatorReader newOperatorReader() {
		return null;
	}

	@Override
	protected OperatorClassReader newOperatorClassReader() {
		return null;
	}

	@Override
	protected ExternalTableReader newExternalTableReader() {
		return null;
	}

	@Override
	protected EventReader newEventReader() {
		return null;
	}

	@Override
	protected DimensionReader newDimensionReader() {
		return null;
	}

	@Override
	protected MaterializedViewLogReader newMaterializedViewLogReader() {
		return null;
	}

	@Override
	protected MaskReader newMaskReader() {
		return null;
	}
}
