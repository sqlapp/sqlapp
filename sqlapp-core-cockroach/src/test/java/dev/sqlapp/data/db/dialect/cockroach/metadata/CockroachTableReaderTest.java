/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CockroachTableReaderTest {
	static Stream<Arguments> rangeBounds() {
		return Stream.of(
				Arguments.of("(MINVALUE)", "(MAXVALUE)"),
				Arguments.of("('A TO B')", "('Z')"),
				Arguments.of("('A) TO (B')", "('Z')"),
				Arguments.of("('A'' TO B')", "('Z')"),
				Arguments.of("(e'A\\' TO B')", "('Z')"),
				Arguments.of("('a', (1 + 2))", "('z', 9)"),
				Arguments.of("(\"a TO b\")", "(\"z\")"));
	}

	@ParameterizedTest
	@MethodSource("rangeBounds")
	void preservesSqlTuples(String low, String high) {
		assertEquals(List.of(low, high), CockroachTableReader.rangeBounds(low + " TO " + high));
	}

	@ParameterizedTest
	@ValueSource(strings = { "('A TO B')", "('unterminated) TO ('Z')", "" })
	void rejectsRangesWithoutAnUnquotedTupleSeparator(String value) {
		assertThrows(IllegalStateException.class, () -> CockroachTableReader.rangeBounds(value));
	}
}
