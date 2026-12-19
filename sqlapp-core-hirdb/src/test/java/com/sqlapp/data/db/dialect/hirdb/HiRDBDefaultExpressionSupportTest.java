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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Difference;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.EvaluationPoint;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TimeBasis;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalTranslator;
import com.sqlapp.data.schemas.Column;

class HiRDBDefaultExpressionSupportTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;
	private final HiRDBDefaultExpressionSupport support = new HiRDBDefaultExpressionSupport(dialect);

	@Test
	void recognizesNativeTimeFunctionsAndTheirSpacedAliases() {
		for (String sql : List.of("CURRENT_DATE", "current date", "((CURRENT_DATE))"))
			assertEquals(TemporalKind.DATE, temporal(sql).kind());
		for (String sql : List.of("CURRENT_TIME", "current time"))
			assertEquals(TemporalKind.TIME, temporal(sql).kind());
		for (int precision : new int[] { 0, 2, 4, 6 })
			for (String name : List.of("CURRENT_TIMESTAMP", "CURRENT TIMESTAMP")) {
				var value = temporal(name + "(" + precision + ")");
				assertEquals(TemporalKind.DATETIME, value.kind());
				assertEquals(precision, value.precision());
				assertEquals(TimeBasis.SERVER_CLOCK, value.basis());
				assertEquals(EvaluationPoint.UNKNOWN, value.point());
			}
		assertEquals(0, temporal("CURRENT_TIMESTAMP").precision());
	}

	@Test
	void refusesInvalidPrecisionQuotedFunctionsAndUnverifiedVariants() {
		for (String sql : List.of("()", "CURRENT_TIMESTAMP()", "CURRENT_TIMESTAMP(1)", "CURRENT_TIMESTAMP(3)",
				"CURRENT_TIMESTAMP(5)", "CURRENT_TIMESTAMP(7)", "CURRENT_TIMESTAMP(-2)", "CURRENT_TIMESTAMP(2.0)",
				"CURRENT_TIMESTAMP(999999999999999)", "CURRENT_TIME(2)", "CURRENT_DATE()",
				"CURRENT_TIMESTAMP USING BES", "\"CURRENT_TIMESTAMP\"", "CURRENT_DATE + 1"))
			assertInstanceOf(DefaultExpression.Unrecognized.class, support.parse(sql, null), sql);
	}

	@Test
	void offersOnlyNativeKindsAndPrecisionWithinColumnCapacity() {
		assertTrue(dialect.supportsDefaultValueFunction());
		assertInstanceOf(HiRDBDefaultExpressionSupport.class, dialect.getDefaultExpressionSupport());
		assertEquals(4, support.temporalCandidates(TemporalKind.DATETIME).size());
		assertTrue(support.temporalCandidates(TemporalKind.DATETIME_WITH_TIME_ZONE).isEmpty());
		assertTrue(support.temporalCandidates(TemporalKind.TIME_WITH_TIME_ZONE).isEmpty());
		var column = new Column("CREATED").setDataType(DataType.TIMESTAMP);
		assertEquals(List.of("CURRENT_TIMESTAMP"),
				support.temporalCandidates(column).stream().map(c -> c.sql()).toList());
		column.setLength(4);
		assertEquals(List.of("CURRENT_TIMESTAMP", "CURRENT_TIMESTAMP(2)", "CURRENT_TIMESTAMP(4)"),
				support.temporalCandidates(column).stream().map(c -> c.sql()).toList());
		column.setLength(3);
		assertTrue(support.temporalCandidates(column).isEmpty());
		column.setLength(6).setArrayDimension(1);
		assertTrue(support.temporalCandidates(column).isEmpty());
	}

	@Test
	void temporalTranslationKeepsUnknownTimingAndClockDifferencesVisible() {
		var postgresTimestamp = new TemporalSemantics(EvaluationPoint.TRANSACTION_START, TimeBasis.SESSION_TIME_ZONE,
				TemporalKind.DATETIME, 6);
		var selected = TemporalTranslator.select(postgresTimestamp, TemporalKind.DATETIME, 6, support).orElseThrow();
		assertEquals("CURRENT_TIMESTAMP(6)", selected.candidate().sql());
		assertTrue(selected.differences().contains(Difference.UNKNOWN_SEMANTICS));
		assertTrue(selected.differences().contains(Difference.TIME_BASIS));
	}

	@Test
	void preservesMixedCharacterLiteralContentAndEscaping() {
		assertEquals(new DefaultExpression.StringLiteral("日'本"), support.parse("M'日''本'", null));
		assertEquals(new DefaultExpression.StringLiteral("plain"), support.parse("'plain'", null));
		var column = new Column("NAME").setDataType(DataType.VARCHAR).setDataTypeName("MVARCHAR");
		assertEquals("M'日''本'", support.stringLiteral("日'本", column));
		column.setDataTypeName(null);
		assertEquals("'日''本'", support.stringLiteral("日'本", column));
		assertEquals("DATE('2026-12-20')", support.dateLiteral("2026-12-20"));
		assertNull(support.sequenceNextValue("APP", "S"));
	}

	@Test
	void withholdsCompoundDefaultsInsteadOfReportingInvalidNativeSqlAsConverted() {
		var source = new Column("TEXT").setDataType(DataType.VARCHAR).setLength(20).setDefaultValue("LOWER('ABC')");
		Dialect standard = new Dialect(() -> null) {
		};
		var result = DefaultValueMigration.convert(source, standard, source.clone(), dialect, null, null);
		assertEquals(DefaultValueMigration.Outcome.REQUIRES_ACTION, result.outcome());
		assertNull(result.targetExpression());
		assertTrue(result.isBlocking());
		assertEquals("LOWER('ABC')", source.getDefaultValue());
		assertNull(support.expressionDefault("1 + 2"));
		assertNull(support.expressionDefault("LOWER('ABC')"));
		assertEquals("CURRENT_USER", support.expressionDefault("CURRENT_USER"));
		assertEquals("USER", support.expressionDefault("USER"));
		assertEquals("'literal'", support.expressionDefault("'literal'"));
	}

	private TemporalSemantics temporal(String sql) {
		return assertInstanceOf(DefaultExpression.CurrentTime.class, support.parse(sql, null)).semantics();
	}
}
