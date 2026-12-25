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

import java.io.StringWriter;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;

/**
 * Declares tables in Java and compiles them to the Schema model.
 *
 * <pre>{@code
 * var result = SchemaDeclaration.builder().declare(Employee.class, Department.class).build().compile(baseline,
 * 		previousScope);
 * result.candidate().writeXml(file);
 * }</pre>
 * <p>
 * The classes use the same annotations and naming rules as
 * {@link SqlappJdbcClient.Builder#register(Class...)}, plus the DDL elements of
 * {@link DbColumn}, {@link DbGenerated}, {@link DbUnique}, {@link DbIndex} and
 * {@link DbForeignKey}. Compiling reads no database and runs no DDL.
 * </p>
 * <ul>
 * <li>Objects of the baseline that are not declared are preserved.</li>
 * <li>Attributes that are not stated keep their baseline value. A new column
 * needs complete information: for example, a {@code String} needs a
 * length.</li>
 * <li>Removing a property or class drops nothing; use
 * {@link Builder#drop(SchemaDrop...)} or {@link Builder#completeScope()}.</li>
 * <li>A rename is never inferred; use
 * {@link Builder#columnRenames(ColumnRenameDeclarations)}.</li>
 * </ul>
 */
public final class SchemaDeclaration {

	/** Letter case of table and column names that follow the naming convention. */
	public enum NameCase {
		/** {@code order_line}, the default. */
		LOWER,
		/** {@code ORDER_LINE}. */
		UPPER
	}

	final List<EntityMapping<?>> mappings;
	final List<DbCommonObject<?>> supplements;
	final List<SchemaDrop> drops;
	final ColumnRenameDeclarations renames;
	final boolean completeScope;
	final NameCase nameCase;
	final String defaultSchema;
	final String productName;
	final int productMajorVersion;
	final int productMinorVersion;

	private SchemaDeclaration(final Builder builder) {
		this.mappings = List.copyOf(builder.mappings.values());
		this.supplements = List.copyOf(builder.supplements);
		this.drops = List.copyOf(builder.drops);
		this.renames = builder.renames;
		this.completeScope = builder.completeScope;
		this.nameCase = builder.nameCase;
		this.defaultSchema = builder.defaultSchema;
		this.productName = builder.productName;
		this.productMajorVersion = builder.productMajorVersion;
		this.productMinorVersion = builder.productMinorVersion;
	}

	public static Builder builder() {
		return new Builder();
	}

	/**
	 * The version of the {@link #structuralFingerprint()} algorithm. Version 1
	 * hashed every annotation of this package as text; version 2 hashes only what
	 * shapes the Schema.
	 */
	public static final int FINGERPRINT_VERSION = 2;

	/** Type annotations that shape the Schema, in this order. */
	private static final List<Class<? extends Annotation>> TYPE_ANNOTATIONS = List.of(DbTable.class, DbUnique.class,
			DbIndex.class, DbForeignKey.class, DbCheck.class, DbSequence.class);

	/** Property annotations that shape the Schema, in this order. */
	private static final List<Class<? extends Annotation>> PROPERTY_ANNOTATIONS = List.of(DbColumn.class,
			DbId.class, DbGenerated.class);

	/**
	 * A digest of what this declaration states about the Schema: the tables and
	 * the columns of the declared types with their structural annotations and
	 * mapping settings, supplements, drops, renames and settings. Runtime-only
	 * metadata, such as {@link DbVersion}, {@link DbChildren} and excluded
	 * properties, is left out, so changing it changes neither this value nor the
	 * SQL. It does not cover the baseline and the previous scope. Equal inputs give
	 * the same value in every run and on every JDK.
	 */
	public String structuralFingerprint() {
		final FingerprintBuilder builder = new FingerprintBuilder().add((long) FINGERPRINT_VERSION);
		builder.startList(mappings.size());
		for (final EntityMapping<?> mapping : mappings) {
			builder.add(mapping.type().getName()).add(mapping.table()).add(mapping.schema()).add(mapping.catalog());
			addAnnotations(builder, mapping.type(), TYPE_ANNOTATIONS);
			final List<EntityBinding.Candidate> properties = EntityBinding.candidates(mapping.type()).stream()
					.filter(p -> !p.isExcluded(mapping) && !p.isChildren(mapping)).toList();
			builder.startList(properties.size());
			for (final EntityBinding.Candidate property : properties) {
				builder.add(property.name()).add(property.type().getName()).add(mapping.columns().get(property.name()))
						.add((long) List.copyOf(mapping.ids()).indexOf(property.name()))
						.add(mapping.generated().contains(property.name()));
				addAnnotations(builder, property.element(), PROPERTY_ANNOTATIONS);
			}
		}
		builder.startList(supplements.size());
		for (final DbCommonObject<?> supplement : supplements) {
			final StringWriter xml = new StringWriter();
			try {
				supplement.writeXml(xml);
			} catch (final XMLStreamException e) {
				throw new SqlappJdbcException("Cannot write the supplemental Schema: " + e.getMessage(), e);
			}
			builder.add(xml.toString());
		}
		builder.startList(drops.size());
		drops.forEach(drop -> builder.add(drop.catalog()).add(drop.toString()));
		builder.startList(renames.declarations().size());
		renames.declarations().forEach(rename -> builder.add(rename.toString()));
		return builder.add(completeScope).add(nameCase.name()).add(defaultSchema).add(productName)
				.add((long) productMajorVersion).add((long) productMinorVersion).sha256();
	}

	private static void addAnnotations(final FingerprintBuilder builder, final AnnotatedElement element,
			final List<Class<? extends Annotation>> types) {
		builder.startList(types.size());
		for (final Class<? extends Annotation> type : types) {
			// Declaration order: indexes and constraints are created in that order.
			final Annotation[] annotations = element.getAnnotationsByType(type);
			builder.startList(annotations.length);
			for (final Annotation annotation : annotations) {
				addAnnotation(builder, annotation);
			}
		}
	}

	/** Each element by name, so that the value does not depend on toString(). */
	private static void addAnnotation(final FingerprintBuilder builder, final Annotation annotation) {
		final Method[] elements = annotation.annotationType().getDeclaredMethods();
		Arrays.sort(elements, java.util.Comparator.comparing(Method::getName));
		builder.add(annotation.annotationType().getName()).startMap(elements.length);
		for (final Method element : elements) {
			builder.add(element.getName());
			try {
				addValue(builder, element.invoke(annotation));
			} catch (final IllegalAccessException | InvocationTargetException e) {
				throw new SqlappJdbcException("Cannot read " + annotation.annotationType().getSimpleName() + "."
						+ element.getName() + ": " + e.getMessage(), e);
			}
		}
	}

	private static void addValue(final FingerprintBuilder builder, final Object value) {
		switch (value) {
		case null -> builder.addNull();
		case final String text -> builder.add(text);
		case final Boolean bool -> builder.add(bool);
		case final Long number -> builder.add(number);
		case final Integer number -> builder.add(number.longValue());
		case final Short number -> builder.add(number.longValue());
		case final Byte number -> builder.add(number.longValue());
		case final Character character -> builder.add(String.valueOf(character));
		case final Enum<?> constant -> builder.add(constant.getDeclaringClass().getName() + "." + constant.name());
		case final Class<?> type -> builder.add(type.getName());
		case final Annotation nested -> addAnnotation(builder, nested);
		default -> {
			if (!value.getClass().isArray()) {
				throw new SqlappJdbcException("Unsupported annotation value " + value.getClass().getName());
			}
			final int length = java.lang.reflect.Array.getLength(value);
			builder.startList(length);
			for (int i = 0; i < length; i++) {
				addValue(builder, java.lang.reflect.Array.get(value, i));
			}
		}
		}
	}

	/** Compiles the declarations alone, for a new database. */
	public SchemaDeclarationResult compile() {
		return compile(null, ManagedScope.EMPTY);
	}

	/**
	 * Overlays the declarations on a copy of the baseline.
	 *
	 * @param baseline      the current schema as a Catalog, a SchemaCollection or a
	 *                      Schema, for example read from exported Schema XML; null
	 *                      for a new database
	 * @param previousScope the scope returned by the previous run, or
	 *                      {@link ManagedScope#EMPTY}
	 * @throws SchemaDeclarationException listing every problem found
	 */
	public SchemaDeclarationResult compile(final DbCommonObject<?> baseline, final ManagedScope previousScope) {
		return compile(baseline, previousScope, BaselineProvenance.EXPORTED_OR_UNKNOWN);
	}

	/**
	 * Overlays the declarations on a copy of the baseline of the given origin.
	 *
	 * @param baseline      the current schema as a Catalog, a SchemaCollection or a
	 *                      Schema; null for a new database
	 * @param previousScope the scope returned by the previous run, or
	 *                      {@link ManagedScope#EMPTY}
	 * @param provenance    where the baseline comes from;
	 *                      {@link BaselineProvenance#DECLARATION_CANDIDATE} needs a
	 *                      baseline
	 * @throws SchemaDeclarationException listing every problem found
	 */
	public SchemaDeclarationResult compile(final DbCommonObject<?> baseline, final ManagedScope previousScope,
			final BaselineProvenance provenance) {
		Objects.requireNonNull(provenance, "provenance");
		if (baseline == null && provenance == BaselineProvenance.DECLARATION_CANDIDATE) {
			throw new IllegalArgumentException("A declaration candidate baseline needs a baseline");
		}
		return new SchemaDeclarationCompiler(this, baseline, Objects.requireNonNull(previousScope, "previousScope"),
				provenance).compile();
	}

	/** Builder of {@link SchemaDeclaration}. */
	public static final class Builder {
		private final Map<Class<?>, EntityMapping<?>> mappings = new LinkedHashMap<>();
		private final List<DbCommonObject<?>> supplements = new ArrayList<>();
		private final List<SchemaDrop> drops = new ArrayList<>();
		private ColumnRenameDeclarations renames = ColumnRenameDeclarations.EMPTY;
		private boolean completeScope;
		private NameCase nameCase = NameCase.LOWER;
		private String defaultSchema;
		private String productName;
		private int productMajorVersion;
		private int productMinorVersion;

		private Builder() {
		}

		/** Declares the tables of these types, in this order. */
		public Builder declare(final Class<?>... types) {
			for (final Class<?> type : types) {
				declare(EntityMapping.of(type));
			}
			return this;
		}

		/**
		 * Declares a table with a programmatic mapping, whose names and markers
		 * override the annotations. Supply column types in a supplement.
		 */
		public Builder declare(final EntityMapping<?> mapping) {
			mappings.put(mapping.type(), mapping);
			return this;
		}

		/**
		 * Adds Schema objects that complete the declarations: missing column details,
		 * check constraints, partitioning, or whole tables, views, sequences and other
		 * objects. An attribute stated differently here and in Java is an error.
		 */
		public Builder supplement(final Catalog catalog) {
			supplements.add(Objects.requireNonNull(catalog, "catalog"));
			return this;
		}

		/** Adds the objects of one schema; see {@link #supplement(Catalog)}. */
		public Builder supplement(final Schema schema) {
			supplements.add(Objects.requireNonNull(schema, "schema"));
			return this;
		}

		/** Drops objects of managed tables explicitly. */
		public Builder drop(final SchemaDrop... values) {
			drops.addAll(Arrays.asList(values));
			return this;
		}

		/**
		 * States that the declarations list every managed object: objects of the
		 * previous scope that are no longer declared are dropped. Objects outside the
		 * scope are still preserved.
		 */
		public Builder completeScope() {
			this.completeScope = true;
			return this;
		}

		/** Column renames, the same declarations that the schema diff uses. */
		public Builder columnRenames(final ColumnRenameDeclarations declarations) {
			this.renames = Objects.requireNonNull(declarations, "declarations");
			return this;
		}

		/** Letter case of new names that follow the naming convention. */
		public Builder nameCase(final NameCase value) {
			this.nameCase = Objects.requireNonNull(value, "value");
			return this;
		}

		/**
		 * Schema of tables that name none. Not needed when the baseline has exactly one
		 * schema.
		 */
		public Builder defaultSchema(final String name) {
			this.defaultSchema = Objects.requireNonNull(name, "name");
			return this;
		}

		/**
		 * The target database, needed when there is no baseline that names it. It is
		 * stored in the candidate, where the DDL generation reads it.
		 */
		public Builder database(final String name, final int majorVersion, final int minorVersion) {
			this.productName = Objects.requireNonNull(name, "name");
			this.productMajorVersion = majorVersion;
			this.productMinorVersion = minorVersion;
			return this;
		}

		public SchemaDeclaration build() {
			return new SchemaDeclaration(this);
		}
	}
}
