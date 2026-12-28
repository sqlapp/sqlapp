/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresIndexReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;

/**
 * Retains vendor index syntax as well as ordinary modeled
 * keys/includes/predicates.
 */
public class CockroachIndexReader extends PostgresIndexReader {
	private final boolean includePrimaryIndexes;

	public CockroachIndexReader(Dialect dialect) {
		this(dialect, true);
	}

	CockroachIndexReader(Dialect dialect, boolean includePrimaryIndexes) {
		super(dialect);
		this.includePrimaryIndexes = includePrimaryIndexes;
	}

	@Override
	protected boolean includePrimaryIndexes() {
		return includePrimaryIndexes;
	}

	@Override
	protected void readDefinition(Index index, String definition) {
		if (definition == null || definition.isBlank())
			throw new IllegalStateException("CockroachDB index definition missing: " + index.getName());
		index.setDefinition(definition);
	}
}
