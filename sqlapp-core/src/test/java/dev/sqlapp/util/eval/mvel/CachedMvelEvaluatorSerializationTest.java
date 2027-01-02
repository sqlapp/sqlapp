/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.util.eval.mvel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.RoundingMode;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CachedMvelEvaluatorSerializationTest {

	public static class Functions {
		public static String tag(final Object value) {
			return "<" + value + ">";
		}
	}

	private static CachedMvelEvaluator copy(final CachedMvelEvaluator evaluator) throws Exception {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
			out.writeObject(evaluator);
		}
		try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			return (CachedMvelEvaluator) in.readObject();
		}
	}

	@Test
	void keepsVariablesAndEveryKindOfImport() throws Exception {
		final CachedMvelEvaluator evaluator = new CachedMvelEvaluator();
		evaluator.addAllStaticMethodsImport(Functions.class);
		evaluator.addImport(java.math.BigInteger.class);
		evaluator.addPackageImport("java.math");
		final CachedMvelEvaluator copy = copy(copy(evaluator));
		final Map<String, Object> context = Map.of("value", 1);
		copy.compile("[\"_index\":value]");
		assertEquals(Map.of("_index", 1), copy.eval("[\"_index\":value]", context));
		assertEquals("<1>", copy.eval("tag(value)", context));
		assertEquals(java.math.BigInteger.ONE, copy.eval("BigInteger.ONE", context));
		assertEquals(RoundingMode.UP, copy.eval("RoundingMode.UP", context));
		assertEquals(true, copy.eval("isEmpty('')", context));
	}
}
