package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ObjectNameHolderWildcardTest {

	@Test
	void constructorEnablesWildcards() {
		final ObjectNameHolder holder = new ObjectNameHolder("T*");
		assertTrue(holder.match(null, null, "T1"));
		assertFalse(holder.match(null, null, "X1"));
	}

	@Test
	void regexCharactersInNamesAreLiteral() {
		final ObjectNameHolder oracleRecycleBin = new ObjectNameHolder("BIN$*");
		assertTrue(oracleRecycleBin.match(null, null, "BIN$ABC==$0"));
		assertFalse(oracleRecycleBin.match(null, null, "BINX"));
		final ObjectNameHolder plus = new ObjectNameHolder("A+(B)*");
		assertTrue(plus.match(null, null, "A+(B)1"));
		assertFalse(plus.match(null, null, "AA(B)1"));
	}

	@Test
	void schemaObjectNameHolderQuotesEachPart() {
		final SchemaObjectNameHolder holder = new SchemaObjectNameHolder("APP$*.T+*");
		assertTrue(holder.match(null, "APP$1", "T+1"));
		assertFalse(holder.match(null, "APP1", "T+1"));
		assertFalse(holder.match(null, "APP$1", "TT1"));
		assertFalse(holder.match(null, null, "T+1"));
	}
}
