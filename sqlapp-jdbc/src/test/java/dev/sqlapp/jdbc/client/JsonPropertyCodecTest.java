/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

class JsonPropertyCodecTest {
	record Body(String title, List<String> tags) {}
	record Properties(@DbJson Body body, @DbJson Map<String, Object> attributes,
			@DbJson Map<String, List<Body>> versions, @DbJson String text,
			@DbJson Integer number, @DbJson int primitive, @DbJson List<Body> bodies,
			@DbJson Body[] array, @DbJson Object any) {}

	private JsonPropertyCodec codec(String name) {
		return codec(name, null);
	}

	private JsonPropertyCodec codec(String name, Boolean ignore) {
		var component = java.util.Arrays.stream(Properties.class.getRecordComponents())
				.filter(c -> c.getName().equals(name)).findFirst().orElseThrow();
		return JsonPropertyCodec.of(Properties.class, name, component, ignore);
	}

	@Test
	void beanRecordAndNestedGenericContainersRoundTrip() {
		Body body = new Body("日本語", List.of("a", "b"));
		assertEquals(body, codec("body").decode(codec("body").encode(body)));
		var versions = Map.of("v1", List.of(body));
		assertEquals(versions, codec("versions").decode(codec("versions").encode(versions)));
		assertEquals(List.of(body), codec("bodies").decode(codec("bodies").encode(List.of(body))));
		assertArrayEquals(new Body[] { body }, (Body[]) codec("array").decode(codec("array").encode(new Body[] { body })));
	}

	@Test
	void mapsKeepDynamicKeysExactNumbersAndNulls() {
		String json = "{\"number\":123456789012345678901234567890,\"fraction\":0.1234567890123456789,"
				+ "\"nested\":{\"Case\":[true,null,\"日本語\"]},\"empty\":{},\"array\":[]}";
		var map = (Map<?, ?>) codec("attributes").decode(json);
		assertInstanceOf(LinkedHashMap.class, map);
		assertEquals(new BigInteger("123456789012345678901234567890"), map.get("number"));
		assertEquals(new BigDecimal("0.1234567890123456789"), map.get("fraction"));
		assertInstanceOf(ArrayList.class, ((Map<?, ?>) map.get("nested")).get("Case"));
		assertEquals(map, codec("attributes").decode(codec("attributes").encode(map)));
		assertEquals(map, codec("attributes", true).decode(json));
	}

	@Test
	void unknownPolicyAppliesToBeansInsideMapsAndLists() {
		String json = "{\"version\":[{\"title\":\"x\",\"tags\":[],\"future\":true}]}";
		var failure = assertThrows(MappingException.class, () -> codec("versions").decode(json));
		assertTrue(failure.getMessage().contains("$.version[0].future"));
		assertEquals(Map.of("version", List.of(new Body("x", List.of()))), codec("versions", true).decode(json));
		assertThrows(MappingException.class, () -> codec("versions", true).decode("{\"v\":[123]}"));
	}

	@Test
	void nullEmptyAndJsonStringsAreDistinct() {
		assertNull(codec("body").decode(null));
		assertNull(codec("body").decode("null"));
		assertNull(codec("body").encode(null));
		assertEquals(new Body(null, null), codec("body").decode("{}"));
		assertEquals(Map.of(), codec("attributes").decode("{}"));
		assertEquals("\"hello\"", codec("text").encode("hello"));
		assertEquals("hello", codec("text").decode("\"hello\""));
		assertThrows(MappingException.class, () -> codec("text").decode("{}"));
		assertThrows(MappingException.class, () -> codec("body").decode(""));
		assertThrows(MappingException.class, () -> codec("primitive").decode("null"));
	}

	@Test
	void malformedAndLossyInputFailsEvenWhenIgnoringUnknownMembers() {
		for (String json : List.of("{", "{} {}", "{\"a\":1,\"a\":2}", "NaN")) {
			assertThrows(MappingException.class, () -> codec("attributes", true).decode(json), json);
		}
		for (String json : List.of("1.2", "2147483648", "\"1\"", "true")) {
			assertThrows(MappingException.class, () -> codec("number").decode(json), json);
		}
		assertThrows(MappingException.class, () -> codec("body").decode(new byte[] { (byte) 0xff }));
	}

	record PrimitiveBody(int count) {}
	record Required(@DbJson PrimitiveBody body) {}
	@Test
	void missingPrimitiveMembersFail() {
		var codec = JsonPropertyCodec.of(Required.class, "body", Required.class.getRecordComponents()[0], null);
		assertThrows(MappingException.class, () -> codec.decode("{}"));
		assertThrows(MappingException.class, () -> codec.decode("{\"count\":null}"));
	}

	static class Generic<T> { @DbJson Map<String, List<T>> body; }
	static class Bound extends Generic<Body> {}
	@Test
	void inheritedBoundGenericTypesArePreserved() throws Exception {
		var codec = JsonPropertyCodec.of(Bound.class, "body", Generic.class.getDeclaredField("body"), null);
		assertEquals(Map.of("v", List.of(new Body("x", null))), codec.decode("{\"v\":[{\"title\":\"x\"}]}"));
	}

	record Invalid(@DbJson Map raw, @DbJson Map<Integer, String> keys, @DbJson List<?> wildcard,
			@DbJson Set<String> set, @DbJson HashMap<String, Object> concrete) {}
	@Test
	void invalidGenericTypesFailAtCompilation() {
		for (var component : Invalid.class.getRecordComponents()) {
			assertThrows(MappingException.class,
					() -> JsonPropertyCodec.of(Invalid.class, component.getName(), component, null), component.getName());
		}
		assertThrows(MappingException.class, () -> JsonPropertyCodec.of(Generic.class, "body",
				Generic.class.getDeclaredField("body"), null));
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Named(@JsonProperty("display_name") String name) {}
	record Annotated(@DbJson Named body) {}
	@Test
	void jsonNamesWorkButAnnotationsCannotWeakenUnknownPolicy() {
		var element = Annotated.class.getRecordComponents()[0];
		var strict = JsonPropertyCodec.of(Annotated.class, "body", element, null);
		assertEquals(new Named("x"), strict.decode("{\"display_name\":\"x\"}"));
		assertThrows(MappingException.class, () -> strict.decode("{\"display_name\":\"x\",\"future\":1}"));
		var ignore = JsonPropertyCodec.of(Annotated.class, "body", element, true);
		assertEquals(new Named("x"), ignore.decode("{\"display_name\":\"x\",\"future\":1}"));
	}

	@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
	record Typed(String name) {}
	record Polymorphic(@DbJson Typed body) {}
	@Test
	void storedTypeNamesCannotChooseAJavaClass() {
		var codec = JsonPropertyCodec.of(Polymorphic.class, "body", Polymorphic.class.getRecordComponents()[0], true);
		assertEquals(new Typed("x"), codec.decode("{\"@class\":\"java.lang.Runtime\",\"name\":\"x\"}"));
	}

	@Test
	void invalidRuntimeMapsNonFiniteNumbersAndCyclesFail() {
		assertThrows(MappingException.class, () -> codec("any").encode(Map.of(1, "x")));
		assertThrows(MappingException.class, () -> codec("any").encode(Map.of("n", Double.NaN)));
		var cyclic = new ArrayList<Object>();
		cyclic.add(cyclic);
		assertThrows(MappingException.class, () -> codec("any").encode(cyclic));
	}
	record DynamicBody(Object value) {}
	record Dynamic(@DbJson DynamicBody body) {}
	@Test
	void invalidValuesInsideBeansAreAlsoRejected() {
		var codec = JsonPropertyCodec.of(Dynamic.class, "body", Dynamic.class.getRecordComponents()[0], null);
		assertThrows(MappingException.class, () -> codec.encode(new DynamicBody(Map.of(1, "x"))));
		assertThrows(MappingException.class, () -> codec.encode(new DynamicBody(Double.NaN)));
	}

	public static class MutableBody {
		public String title = "initial";
		public List<String> tags = List.of("default");
	}
	record Mutable(@DbJson MutableBody body) {}
	@Test
	void missingReferenceMembersBecomeNullRatherThanInventedDefaults() {
		var codec = JsonPropertyCodec.of(Mutable.class, "body", Mutable.class.getRecordComponents()[0], null);
		var value = (MutableBody) codec.decode("{}");
		assertNull(value.title);
		assertNull(value.tags);
	}

	record Bytes(@DbJson byte[] body) {}
	@Test
	void byteArraysAreJsonArraysRatherThanImplicitBase64Strings() {
		var codec = JsonPropertyCodec.of(Bytes.class, "body", Bytes.class.getRecordComponents()[0], null);
		assertEquals("[1,-2]", codec.encode(new byte[] {1, -2}));
		assertArrayEquals(new byte[] {1, -2}, (byte[]) codec.decode("[1,-2]"));
		assertThrows(MappingException.class, () -> codec.decode("[255]"));
	}

}
