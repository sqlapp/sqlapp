/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres92SchemaReader;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.schemas.Schema;

/**
 * openGauss schema reader: the PostgreSQL 9.2 readers with openGauss tables,
 * materialized views, synonyms, packages and row-level security policies.
 */
public class OpenGaussSchemaReader extends Postgres92SchemaReader {
	public OpenGaussSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new OpenGaussTableReader(this.getDialect());
	}

	@Override
	protected DomainReader newDomainReader() {
		return new OpenGaussDomainReader(this.getDialect());
	}

	@Override
	protected TypeReader newTypeReader() {
		return new OpenGaussTypeReader(this.getDialect());
	}

	@Override
	protected ViewReader newViewReader() {
		return new OpenGaussViewReader(this.getDialect());
	}

	@Override
	protected MaterializedViewReader newMaterializedViewReader() {
		return new OpenGaussMaterializedViewReader(this.getDialect());
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new OpenGaussFunctionReader(this.getDialect());
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return new OpenGaussSynonymReader(this.getDialect());
	}

	@Override
	protected PackageReader newPackageReader() {
		return new OpenGaussPackageReader(this.getDialect());
	}

	@Override
	protected PackageBodyReader newPackageBodyReader() {
		return new OpenGaussPackageBodyReader(this.getDialect());
	}

	/**
	 * Adds the row-level security policies, which PostgreSQL reads from
	 * {@code pg_policy} and openGauss keeps in {@code pg_rlspolicy}.
	 */
	@Override
	protected void setSchemaAfter(final Connection connection, final Schema schema) {
		super.setSchemaAfter(connection, schema);
		final var policies = getDialect().withMetadataConnection(connection, c -> {
			try {
				return OpenGaussPolicyReader.read(c, schema.getName());
			} catch (final SQLException exception) {
				throw new IllegalStateException(
						"Failed to read row-level security policies in schema " + schema.getName(), exception);
			}
		});
		if (!policies.isEmpty()) {
			final var objects = new ArrayList<>(PostgresSchemaObjects.get(schema));
			objects.addAll(policies);
			PostgresSchemaObjects.set(schema, objects);
		}
	}
}
