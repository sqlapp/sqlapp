/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.maven;

import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;

/**
 * A table in a goal configuration: {@code <table>EMPLOYEE</table>}, or nested
 * {@code catalog}, {@code schema} and {@code name} elements. Names are literal;
 * dots are not split.
 */
public class TableName {
	String catalog;
	String schema;
	String name;

	/** Called by Maven for an element that contains only text. */
	public void set(final String value) {
		name = value;
	}

	TableSelector toSelector() {
		return new TableSelector(catalog, schema, name);
	}
}
