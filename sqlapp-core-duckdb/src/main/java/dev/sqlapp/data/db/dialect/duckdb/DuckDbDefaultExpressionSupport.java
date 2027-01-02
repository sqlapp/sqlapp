/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb;

import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import dev.sqlapp.data.db.dialect.defaultvalue.StandardDefaultExpressionSupport;

/** Column defaults of DuckDB that take the next value of a sequence. */
public class DuckDbDefaultExpressionSupport extends StandardDefaultExpressionSupport {

	public DuckDbDefaultExpressionSupport(final Dialect dialect) {
		super(dialect);
	}

	/** {@code nextval('[schema.]name')}. */
	@Override
	protected DefaultExpression.SequenceNextValue parseSequence(final List<Token> tokens) {
		if (tokens.size() != 4 || !tokens.get(0).isName("nextval") || !tokens.get(1).isSymbol("(")
				|| tokens.get(2).type() != DefaultExpressionTokens.Type.STRING || !tokens.get(3).isSymbol(")")) {
			return null;
		}
		final List<Token> name = DefaultExpressionTokens.tokenize(tokens.get(2).text());
		return name == null ? null : sequenceName(name);
	}

	@Override
	public String sequenceNextValue(final String schema, final String name) {
		return "nextval('" + qualifiedName(schema, name).replace("'", "''") + "')";
	}
}
