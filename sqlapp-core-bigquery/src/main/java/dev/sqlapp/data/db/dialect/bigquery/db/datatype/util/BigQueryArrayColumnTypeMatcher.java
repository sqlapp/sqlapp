/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.db.datatype.util;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import dev.sqlapp.data.db.datatype.util.ColumnTypeMatcherWrapper;
import dev.sqlapp.data.db.datatype.util.TypeInformation;

/**
 * Matches BigQuery {@code ARRAY<...>} types by delegating element matching to
 * the wrapped matcher.
 */
public class BigQueryArrayColumnTypeMatcher implements ColumnTypeMatcher, ColumnTypeMatcherWrapper {

	private static final Pattern ARRAY_PATTERN = Pattern.compile("^ARRAY\\s*<(?<dataTypeName>.+)>$",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private final ColumnTypeMatcher internalMatcher;

	public BigQueryArrayColumnTypeMatcher(final ColumnTypeMatcher internalMatcher) {
		this.internalMatcher = internalMatcher;
	}

	@Override
	public Optional<TypeInformation> match(final String productDataType) {
		if (productDataType == null) {
			return Optional.empty();
		}
		final String trimmed = productDataType.trim();
		final Matcher matcher = ARRAY_PATTERN.matcher(trimmed);
		if (matcher.matches()) {
			final String elementType = matcher.group("dataTypeName").trim();
			final Optional<TypeInformation> op = internalMatcher.match(elementType);
			if (op.isPresent()) {
				op.get().setArrayDimension(1);
				return op;
			}
			return Optional.empty();
		}
		return internalMatcher.match(trimmed);
	}

	@Override
	public ColumnTypeMatcher copy() {
		return new BigQueryArrayColumnTypeMatcher(internalMatcher.copy());
	}

	@Override
	public ColumnTypeMatcher getInternal() {
		return internalMatcher;
	}
}
