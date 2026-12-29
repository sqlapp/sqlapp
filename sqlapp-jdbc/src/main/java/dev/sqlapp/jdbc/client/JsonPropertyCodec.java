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

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.JsonConverter;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;

/** Immutable, property-scoped JSON policy shared by every entity read/write path. */
final class JsonPropertyCodec {
	private final ObjectMapper mapper;
	private final ObjectReader reader;
	private final JavaType type;
	private final String label;
	private final boolean ignoreUnknown;
	private final Map<JavaType, List<tools.jackson.databind.introspect.BeanPropertyDefinition>> properties =
			new java.util.concurrent.ConcurrentHashMap<>();

	private JsonPropertyCodec(Class<?> owner, String name, Type generic, Class<?> declaring,
			boolean ignoreUnknown) {
		this(owner, name, generic, declaring, ignoreUnknown, true);
	}

	private JsonPropertyCodec(Class<?> owner, String name, Type generic, Class<?> declaring,
			boolean ignoreUnknown, boolean prepareReader) {
		this.label = owner.getName() + "." + name;
		this.ignoreUnknown = ignoreUnknown;
		// Keep existing date/time modules, but isolate stricter entity JSON policy.
		final var module = new tools.jackson.databind.module.SimpleModule("EntityJsonKeys");
		module.addKeySerializer(Object.class, new tools.jackson.databind.ValueSerializer<Object>() {
			@Override
			public void serialize(Object value, tools.jackson.core.JsonGenerator generator,
					tools.jackson.databind.SerializationContext context) {
				if (!(value instanceof String key)) {
					throw new MappingException("JSON property " + label + " requires String Map keys");
				}
				generator.writeName(key);
			}
		});
		module.addSerializer(byte[].class, new tools.jackson.databind.ValueSerializer<byte[]>() {
			@Override
			public void serialize(byte[] value, tools.jackson.core.JsonGenerator generator,
					tools.jackson.databind.SerializationContext context) {
				generator.writeStartArray();
				for (byte item : value) {
					generator.writeNumber(item);
				}
				generator.writeEndArray();
			}
		});
		this.mapper = ((tools.jackson.databind.json.JsonMapper) new JsonConverter().getObjectMapper()).rebuild()
				.annotationIntrospector(new PolicyIntrospector())
				.addModule(module)
				.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
				.disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
				.disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
				.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
						DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
						DeserializationFeature.USE_BIG_INTEGER_FOR_INTS,
						DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
				.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, !ignoreUnknown)
				.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
				.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
				.build();
		JavaType context = mapper.constructType(owner).findSuperType(declaring);
		if (context == null) {
			context = mapper.constructType(owner);
		}
		requireConcrete(generic, context);
		this.type = mapper.getTypeFactory().resolveMemberType(generic, context.getBindings());
		validateType(type, new HashSet<>());
		this.reader = prepareReader ? mapper.readerFor(type) : null;
	}

	static void validateGeneratedType(final Type generic, final boolean ignoreUnknown) {
		// Validation must not eagerly instantiate user-defined JSON deserializers.
		new JsonPropertyCodec(Object.class, "generated", generic, Object.class, ignoreUnknown, false);
	}

	static JsonPropertyCodec of(Class<?> owner, String name, AnnotatedElement element, Boolean override) {
		DbJson annotation = element == null ? null : element.getAnnotation(DbJson.class);
		if (override == null && annotation == null) {
			return null;
		}
		Type generic = element instanceof Field field ? field.getGenericType()
				: element instanceof RecordComponent component ? component.getGenericType() : null;
		Class<?> declaring = element instanceof Field field ? field.getDeclaringClass()
				: element instanceof RecordComponent component ? component.getDeclaringRecord() : owner;
		if (generic == null) {
			throw new MappingException("JSON property " + owner.getName() + "." + name + " needs a field or record component");
		}
		return new JsonPropertyCodec(owner, name, generic, declaring,
				override != null ? override : annotation.ignoreUnknownProperties());
	}

	static boolean declared(EntityMapping<?> mapping, EntityBinding.Candidate candidate) {
		return mapping.jsonProperties().containsKey(candidate.name())
				|| candidate.element().isAnnotationPresent(DbJson.class);
	}

	static void checkRole(EntityMapping<?> mapping, EntityBinding.Candidate candidate, boolean audit) {
		if (declared(mapping, candidate) && (candidate.isExcluded(mapping) || candidate.isChildren(mapping)
				|| candidate.isId(mapping) || candidate.isGenerated(mapping) || candidate.isVersion(mapping) || audit)) {
			throw new MappingException("JSON property " + mapping.type().getName() + "." + candidate.name()
					+ " cannot be excluded, a relationship, an id, generated, a version or an audit value");
		}
	}

	void checkColumn(Column column) {
		checkColumn(column, label);
	}

	static void checkColumn(final Column column, final String label) {
		var dataType = column.getDataType();
		if (dataType == null || !(dataType.isJson() || dataType.isCharacter()) || column.getArrayDimension() > 0) {
			throw new MappingException("JSON property " + label + " needs a JSON/JSONB or textual column, not "
					+ column.getName() + " (" + dataType + ")");
		}
	}

	Object read(ResultSet rows, int index) throws SQLException {
		// JDBC getString is the driver's explicit JSON text conversion (including
		// H2 bytes and PostgreSQL wrappers); never serialize the driver object.
		return decode(rows.getString(index));
	}

	Object decode(Object raw) {
		if (raw == null) {
			if (type.isPrimitive()) {
				throw failure("read", "$", null);
			}
			return null;
		}
		try {
			JsonNode tree;
			if (raw instanceof byte[] bytes) {
				String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
						.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
				tree = mapper.readTree(text);
			} else if (raw instanceof Clob clob) {
				try {
					try (Reader source = clob.getCharacterStream()) {
						tree = mapper.readTree(source);
					}
				} finally {
					clob.free();
				}
			} else if (raw instanceof CharSequence text) {
				tree = mapper.readTree(text.toString());
			} else {
				throw failure("read unsupported JDBC value", "$", null);
			}
			if (tree == null || tree.isMissingNode()) {
				throw failure("read empty document", "$", null);
			}
			validateValue(tree, type, "$", false);
			return reader.readValue(tree);
		} catch (MappingException e) {
			throw e;
		} catch (IOException | SQLException | RuntimeException e) {
			throw failure("read", "$", e);
		}
	}

	Object encode(Object value) {
		if (value == null) {
			if (type.isPrimitive()) {
				throw failure("write", "$", null);
			}
			return null;
		}
		try {
			checkDynamic(value, new java.util.IdentityHashMap<>(), "$", 0);
			String text = mapper.writeValueAsString(value);
			// Validate serialized shape too, without running user deserializers.
			validateValue(mapper.readTree(text), type, "$", true);
			return text;
		} catch (MappingException e) {
			throw e;
		} catch (RuntimeException e) {
			throw failure("write", "$", e);
		}
	}

	private List<tools.jackson.databind.introspect.BeanPropertyDefinition> properties(JavaType target) {
		return properties.computeIfAbsent(target, key -> List.copyOf(mapper._deserializationContext()
				.introspectBeanDescriptionForCreation(key).findProperties()));
	}

	private void requireConcrete(Type generic, JavaType context) {
		if (generic instanceof WildcardType) {
			throw invalidType("wildcard; declare concrete JSON types");
		}
		if (generic instanceof TypeVariable<?> variable && context.getBindings().findBoundType(variable.getName()) == null) {
			throw invalidType("unresolved type variable; bind the JSON property's type");
		}
		if (generic instanceof ParameterizedType parameterized) {
			for (Type argument : parameterized.getActualTypeArguments()) {
				requireConcrete(argument, context);
			}
		} else if (generic instanceof GenericArrayType array) {
			requireConcrete(array.getGenericComponentType(), context);
		}
	}

	private void validateType(JavaType target, Set<JavaType> visited) {
		if (!visited.add(target)) {
			return;
		}
		Class<?> raw = target.getRawClass();
		if (raw == char.class || raw == Character.class) {
			throw invalidType("use String for JSON text values");
		}
		if (Map.class.isAssignableFrom(raw)) {
			if (raw != Map.class || target.getBindings().size() != 2 || !target.getKeyType().hasRawClass(String.class)) {
				throw invalidType("use Map<String, T> with a concrete value type");
			}
			validateType(target.getContentType(), visited);
		} else if (Collection.class.isAssignableFrom(raw)) {
			if (raw != List.class || target.getBindings().size() != 1) {
				throw invalidType("use List<T> with a concrete element type");
			}
			validateType(target.getContentType(), visited);
		} else if (target.isArrayType()) {
			validateType(target.getContentType(), visited);
		} else if (!scalar(target)) {
			if (target.isInterface() || target.isAbstract() || raw.getName().startsWith("java.")) {
				throw invalidType("use a concrete Bean, record, Map<String, T> or List<T>");
			}
			for (var property : properties(target)) {
				if (property.couldDeserialize()) {
					var member = property.getPrimaryMember();
					if (member != null) {
						JavaType context = target.findSuperType(member.getDeclaringClass());
						if (member.getMember() instanceof Field field) {
							requireConcrete(field.getGenericType(), context);
						} else if (member instanceof tools.jackson.databind.introspect.AnnotatedParameter parameter) {
							if (parameter.getMember() instanceof java.lang.reflect.Constructor<?> constructor) {
								requireConcrete(constructor.getGenericParameterTypes()[parameter.getIndex()], context);
							}
						} else if (member.getMember() instanceof java.lang.reflect.Method method) {
							requireConcrete(method.getParameterCount() == 1 ? method.getGenericParameterTypes()[0]
									: method.getGenericReturnType(), context);
						}
					}
					validateType(property.getPrimaryType(), visited);
				}
			}
		}
	}

	private static boolean scalar(JavaType target) {
		Class<?> raw = target.getRawClass();
		return raw == Object.class || raw == String.class || raw == Boolean.class || raw.isPrimitive()
				|| Number.class.isAssignableFrom(raw);
	}

	private void validateValue(JsonNode value, JavaType target, String path, boolean writing) {
		if (value == null || value.isNull()) {
			if (target.isPrimitive()) {
				throw failure("convert null", path, null);
			}
			return;
		}
		Class<?> raw = target.getRawClass();
		if (raw == Object.class) {
			return;
		}
		if (target.isMapLikeType()) {
			require(value.isObject(), path);
			for (var entry : value.properties()) {
				validateValue(entry.getValue(), target.getContentType(), path + "." + entry.getKey(), writing);
			}
		} else if (target.isArrayType() || target.isCollectionLikeType()) {
			require(value.isArray(), path);
			int i = 0;
			for (JsonNode item : value) {
				validateValue(item, target.getContentType(), path + "[" + i++ + "]", writing);
			}
		} else if (raw == String.class) {
			require(value.isString(), path);
		} else if (raw == boolean.class || raw == Boolean.class) {
			require(value.isBoolean(), path);
		} else if (raw.isPrimitive() || Number.class.isAssignableFrom(raw)) {
			require(value.isNumber(), path);
			if (raw == float.class || raw == Float.class) {
				require(Float.isFinite(value.floatValue()), path);
			} else if (raw == double.class || raw == Double.class) {
				require(Double.isFinite(value.doubleValue()), path);
			}
			if (raw == byte.class || raw == Byte.class || raw == short.class || raw == Short.class
					|| raw == int.class || raw == Integer.class || raw == long.class || raw == Long.class
					|| raw == java.math.BigInteger.class) {
				require(value.isIntegralNumber(), path);
				int bits = raw == byte.class || raw == Byte.class ? 8
						: raw == short.class || raw == Short.class ? 16
								: raw == int.class || raw == Integer.class ? 32 : 64;
				if (raw != java.math.BigInteger.class) {
					require(value.bigIntegerValue().bitLength() < bits, path);
				}
			}
		} else {
			require(value.isObject(), path);
			var properties = properties(target);
			Set<String> known = new HashSet<>();
			for (var property : properties) {
				if (property.couldDeserialize()) {
					known.add(property.getName());
					JsonNode member = value.get(property.getName());
					if (member == null && property.isRequired() && !writing) {
						throw failure("read required member", path + "." + property.getName(), null);
					}
					if (member == null && !writing && !property.getPrimaryType().isPrimitive()) {
						((tools.jackson.databind.node.ObjectNode) value).putNull(property.getName());
					}
					validateValue(member, property.getPrimaryType(), path + "." + property.getName(), writing);
				}
			}
			if (!ignoreUnknown && !writing) {
				for (String name : value.propertyNames()) {
					require(known.contains(name), path + "." + name);
				}
			}
		}
	}

	private void require(boolean valid, String path) {
		if (!valid) {
			throw failure("convert", path, null);
		}
	}

	private void checkDynamic(Object value, java.util.IdentityHashMap<Object, Boolean> ancestors,
			String path, int depth) {
		if (depth > 500) {
			throw failure("write excessive nesting", path, null);
		}
		if (value instanceof Double d && !Double.isFinite(d) || value instanceof Float f && !Float.isFinite(f)) {
			throw failure("write non-finite number", path, null);
		}
		if (!(value instanceof Map || value instanceof Iterable || value != null && value.getClass().isArray())) {
			return;
		}
		if (ancestors.put(value, Boolean.TRUE) != null) {
			throw failure("write cyclic value", path, null);
		}
		try {
			if (value instanceof Map<?, ?> map) {
				for (var entry : map.entrySet()) {
					require(entry.getKey() instanceof String, path);
					checkDynamic(entry.getValue(), ancestors, path + "." + entry.getKey(), depth + 1);
				}
			} else if (value instanceof Iterable<?> items) {
				int i = 0;
				for (Object item : items) {
					checkDynamic(item, ancestors, path + "[" + i++ + "]", depth + 1);
				}
			} else {
				for (int i = 0; i < java.lang.reflect.Array.getLength(value); i++) {
					checkDynamic(java.lang.reflect.Array.get(value, i), ancestors, path + "[" + i + "]", depth + 1);
				}
			}
		} finally {
			ancestors.remove(value);
		}
	}

	private MappingException invalidType(String reason) {
		return new MappingException("JSON property " + label + ": " + reason);
	}

	private MappingException failure(String operation, String path, Throwable cause) {
		if (cause instanceof tools.jackson.core.JacksonException jackson && !jackson.getPath().isEmpty()) {
			path = jackson.getPathReference();
		}
		return new MappingException("Cannot " + operation + " JSON property " + label + " at " + path
				+ " as " + type.toCanonical(), cause);
	}

	/** Keep naming/visibility annotations; policy and type loading are property-owned. */
	private static final class PolicyIntrospector extends JacksonAnnotationIntrospector {
		private static final long serialVersionUID = 1L;

		@Override
		public JsonIgnoreProperties.Value findPropertyIgnoralByName(MapperConfig<?> config, Annotated annotated) {
			JsonIgnoreProperties.Value value = super.findPropertyIgnoralByName(config, annotated);
			return value == null ? null : value.withoutIgnoreUnknown();
		}

		@Override
		public JsonTypeInfo.Value findPolymorphicTypeInfo(MapperConfig<?> config, Annotated annotated) {
			return null;
		}
	}
}
