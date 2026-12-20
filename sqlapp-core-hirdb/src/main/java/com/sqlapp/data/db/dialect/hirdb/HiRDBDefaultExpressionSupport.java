/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;
import com.sqlapp.data.db.dialect.defaultvalue.StandardDefaultExpressionSupport;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalCandidate;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.EvaluationPoint;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TimeBasis;
import com.sqlapp.data.schemas.Column;

/**
 * HiRDB V10 value functions and mixed-character string literals for migration.
 */
public class HiRDBDefaultExpressionSupport extends StandardDefaultExpressionSupport {

	/**
	 * Creates expression support.
	 * 
	 * @param dialect owning HiRDB dialect
	 */
	public HiRDBDefaultExpressionSupport(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected DefaultExpression parseLiteral(List<Token> tokens, Column column) {
		if (tokens.size() == 2 && tokens.getFirst().isKeyword("M") && tokens.getLast().type() == Type.STRING
				&& tokens.getFirst().end() == tokens.getLast().start())
			return new DefaultExpression.StringLiteral(tokens.getLast().text());
		return super.parseLiteral(tokens, column);
	}

	@Override
	protected DefaultExpression parseExpression(List<Token> tokens, Column column) {
		if (tokens.isEmpty())
			return null;
		int end = 1;
		String name = tokens.getFirst().text().toUpperCase(java.util.Locale.ROOT);
		if (tokens.getFirst().isKeyword("CURRENT") && tokens.size() >= 2 && tokens.get(1).type() == Type.IDENTIFIER) {
			name = "CURRENT_" + tokens.get(1).text().toUpperCase(java.util.Locale.ROOT);
			end = 2;
		} else if (tokens.getFirst().type() != Type.IDENTIFIER)
			return null;
		TemporalKind kind = switch (name) {
		case "CURRENT_DATE" -> TemporalKind.DATE;
		case "CURRENT_TIME" -> TemporalKind.TIME;
		case "CURRENT_TIMESTAMP" -> TemporalKind.DATETIME;
		default -> null;
		};
		if (kind == null)
			return null;
		int precision = 0;
		if (tokens.size() != end) {
			if (kind != TemporalKind.DATETIME || tokens.size() != end + 3 || !tokens.get(end).isSymbol("(")
					|| tokens.get(end + 1).type() != Type.NUMBER || !tokens.get(end + 2).isSymbol(")"))
				return null;
			try {
				precision = Integer.parseInt(tokens.get(end + 1).text());
			} catch (NumberFormatException ex) {
				return null;
			}
			if (!List.of(0, 2, 4, 6).contains(precision))
				return null;
		}
		return new DefaultExpression.CurrentTime(semantics(kind, precision));
	}

	private static TemporalSemantics semantics(TemporalKind kind, int precision) {
		// The manual guarantees equal values in one SQL statement, but does not
		// establish transaction/statement-start timing for INSERT defaults or pdload.
		return new TemporalSemantics(EvaluationPoint.UNKNOWN, TimeBasis.SERVER_CLOCK, kind, precision);
	}

	@Override
	public List<TemporalCandidate> temporalCandidates(TemporalKind kind) {
		if (kind == null)
			return List.of();
		return switch (kind) {
		case DATE -> List.of(new TemporalCandidate("CURRENT_DATE", semantics(kind, 0)));
		case TIME -> List.of(new TemporalCandidate("CURRENT_TIME", semantics(kind, 0)));
		case DATETIME -> List.of(0, 2, 4, 6).stream().map(
				p -> new TemporalCandidate("CURRENT_TIMESTAMP" + (p == 0 ? "" : "(" + p + ")"), semantics(kind, p)))
				.toList();
		default -> List.of();
		};
	}

	@Override
	public List<TemporalCandidate> temporalCandidates(Column column) {
		if (column.getArrayDimension() != 0)
			return List.of();
		TemporalKind kind = storedKind(column);
		if (kind == TemporalKind.DATETIME) {
			long precision = column.getLength() == null ? 0 : column.getLength();
			if (precision != 0 && precision != 2 && precision != 4 && precision != 6)
				return List.of();
			return temporalCandidates(kind).stream().filter(c -> c.semantics().precision() <= precision).toList();
		}
		return temporalCandidates(kind);
	}

	@Override
	public String stringLiteral(String value, Column column) {
		String type = column == null ? null : column.getDataTypeName();
		return ("MCHAR".equalsIgnoreCase(type) || "MVARCHAR".equalsIgnoreCase(type) ? "M" : "")
				+ getDialect().toStringLiteral(value);
	}

	@Override
	public String dateLiteral(String iso) {
		return "DATE(" + getDialect().toStringLiteral(iso) + ")";
	}

	@Override
	public String booleanDefaultLiteral(boolean value, Column column) {
		return column.getDataType() == com.sqlapp.data.db.datatype.DataType.SMALLINT ? (value ? "1" : "0") : null;
	}

	@Override
	public String expressionDefault(String sql) {
		// CREATE TABLE permits constants and USER/current-time value functions,
		// rather than arbitrary function calls or arithmetic expressions.
		List<Token> all = DefaultExpressionTokens.tokenize(sql);
		if (all == null)
			return null;
		List<Token> tokens = DefaultExpressionTokens.unwrap(all);
		if (tokens.size() == 1 && (tokens.getFirst().isKeyword("USER") || tokens.getFirst().isKeyword("CURRENT_USER")))
			return sql;
		return parse(sql, null) instanceof DefaultExpression.Unrecognized ? null : sql;
	}
}
