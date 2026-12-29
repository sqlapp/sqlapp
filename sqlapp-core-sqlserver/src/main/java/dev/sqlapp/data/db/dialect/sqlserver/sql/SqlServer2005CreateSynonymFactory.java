/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSynonymFactory;
import dev.sqlapp.data.schemas.Synonym;

/** SQL Server 2005+ synonyms, including multipart sys.synonyms.base_object_name. */
public class SqlServer2005CreateSynonymFactory extends AbstractCreateSynonymFactory<SqlServerSqlBuilder> {
	@Override
	protected void addCreateObject(final Synonym obj, final SqlServerSqlBuilder builder) {
		if (obj.getName() == null || obj.getName().isBlank())
			throw new IllegalArgumentException("SQL Server synonym name is required");
		if (obj.getDbLinkName() != null)
			throw new IllegalArgumentException("SQL Server synonym targets use objectName, not dbLinkName");
		final List<String> parts;
		if (obj.getObjectSchemaName() != null) {
			if (obj.getObjectSchemaName().isBlank() || obj.getObjectName() == null || obj.getObjectName().isBlank())
				throw new IllegalArgumentException("SQL Server synonym target schema and object must not be blank");
			parts = List.of(obj.getObjectSchemaName(), obj.getObjectName());
		} else {
			parts = targetParts(obj.getObjectName());
		}
		builder.setForceQuoteNames(true);
		builder.create().synonym().name(obj, getOptions().isDecorateSchemaName()).space().for_().space();
		// Empty middle parts (database..object) must keep their separators.
		for (int i = 0; i < parts.size(); i++) {
			if (i > 0)
				builder._add(".");
			if (!parts.get(i).isEmpty())
				builder._add(getDialect().quoteIdentifier(parts.get(i)));
		}
	}

	/** Decode identifiers rather than copying catalog text into executable SQL. */
	static List<String> targetParts(final String text) {
		if (text == null || text.isBlank())
			throw new IllegalArgumentException("SQL Server synonym target object is required");
		final List<String> parts = new ArrayList<>();
		int offset = 0;
		while (true) {
			while (offset < text.length() && Character.isWhitespace(text.charAt(offset)))
				offset++;
			final StringBuilder part = new StringBuilder();
			if (offset < text.length() && (text.charAt(offset) == '[' || text.charAt(offset) == '"')) {
				final char end = text.charAt(offset++) == '[' ? ']' : '"';
				boolean closed = false;
				while (offset < text.length()) {
					final char c = text.charAt(offset++);
					if (c == end) {
						if (offset < text.length() && text.charAt(offset) == end) {
							offset++;
						} else {
							closed = true;
							break;
						}
					}
					part.append(c);
				}
				if (!closed || part.isEmpty())
					throw invalidTarget(text);
			} else {
				while (offset < text.length()) {
					final char c = text.charAt(offset);
					if (c == '.' || Character.isWhitespace(c))
						break;
					if (!(Character.isLetterOrDigit(c) || c == '_' || c == '@' || c == '#' || c == '$'))
						throw invalidTarget(text);
					part.append(c);
					offset++;
				}
			}
			parts.add(part.toString());
			while (offset < text.length() && Character.isWhitespace(text.charAt(offset)))
				offset++;
			if (offset == text.length())
				break;
			if (text.charAt(offset++) != '.' || parts.size() >= 4)
				throw invalidTarget(text);
		}
		if (parts.getFirst().isEmpty() || parts.getLast().isEmpty())
			throw invalidTarget(text);
		return parts;
	}

	private static IllegalArgumentException invalidTarget(final String text) {
		return new IllegalArgumentException("SQL Server synonym target must be a one- to four-part identifier: " + text);
	}
}
