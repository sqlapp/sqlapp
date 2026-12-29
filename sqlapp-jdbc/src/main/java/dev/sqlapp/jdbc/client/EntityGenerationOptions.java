/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.datatype.DataType;

/**
 * Immutable generation choices. Ordinary use needs only
 * builder(packageName).build().
 */
public final class EntityGenerationOptions {
	public enum Qualification {
		AUTO, ALWAYS, NEVER
	}

	/**
	 * Null qualifiers match any qualifier, but the final match must be unique.
	 * Names are literal.
	 * 
	 * @param catalog optional catalog selector
	 * @param schema  optional schema selector
	 * @param name    literal table name, never split on dots
	 */
	public record TableSelector(String catalog, String schema, String name) {
		public TableSelector(final String name) {
			this(null, null, name);
		}
	}

	/**
	 * Per-column choices. Null means unspecified; primitive Java scalar types are
	 * boxed.
	 * 
	 * @param propertyName optional explicit property name
	 * @param javaType     qualified class name or array form, without
	 *                     source expressions; JSON mappings also allow concrete generic types
	 * @param generated    optional generated marker; false cannot negate
	 *                     identity/sequence, and ROWVERSION rejects either value
	 * @param exclude      omit the column; cannot be combined with any other choice
	 *                     or exclude a primary-key column
	 * @param json         emit DbJson when true; false or null keeps scalar conversion
	 * @param ignoreUnknownProperties optional DbJson policy; requires json=true
	 */
	public record ColumnOverride(String propertyName, String javaType, Boolean generated, boolean exclude,
			Boolean json, Boolean ignoreUnknownProperties) {
		public ColumnOverride(final String propertyName, final String javaType, final Boolean generated,
				final boolean exclude) {
			this(propertyName, javaType, generated, exclude, null, null);
		}

		public static ColumnOverride excludeColumn() {
			return new ColumnOverride(null, null, null, true);
		}
	}

	/**
	 * Overrides for one uniquely resolved selected table.
	 * 
	 * @param table     literal table selector
	 * @param className optional explicit simple class name
	 * @param columns   choices keyed by exact literal column names
	 */
	public record TableOverride(TableSelector table, String className, Map<String, ColumnOverride> columns) {
		public TableOverride {
			columns = Collections.unmodifiableMap(new LinkedHashMap<>(columns));
		}
	}

	/**
	 * A default for one SQL DataType; a column's javaType takes precedence.
	 * 
	 * @param dataType SQL data type
	 * @param javaType Java class name or array form
	 */
	public record TypeMapping(DataType dataType, String javaType) {
	}

	private final String packageName;
	private final List<TableSelector> tables;
	private final boolean tableSelection;
	private final List<TableOverride> overrides;
	private final List<TypeMapping> typeMappings;
	private final Qualification catalog;
	private final Qualification schema;
	private final List<Path> validationClasspath;

	private EntityGenerationOptions(final Builder b) {
		packageName = b.packageName;
		tableSelection = b.tableSelection;
		tables = Collections.unmodifiableList(new ArrayList<>(b.tables));
		overrides = Collections.unmodifiableList(new ArrayList<>(b.overrides));
		typeMappings = Collections.unmodifiableList(new ArrayList<>(b.typeMappings));
		catalog = b.catalog;
		schema = b.schema;
		validationClasspath = List.copyOf(b.validationClasspath);
	}

	public static Builder builder(final String packageName) {
		return new Builder(packageName);
	}

	public String packageName() {
		return packageName;
	}

	public List<TableSelector> tables() {
		return tables;
	}

	/**
	 * Distinguishes no selection (all ordinary tables) from an explicit empty
	 * selection (an error).
	 */
	public boolean hasTableSelection() {
		return tableSelection;
	}

	public List<TableOverride> overrides() {
		return overrides;
	}

	public List<TypeMapping> typeMappings() {
		return typeMappings;
	}

	public Qualification catalog() {
		return catalog;
	}

	public Qualification schema() {
		return schema;
	}

	public List<Path> validationClasspath() {
		return validationClasspath;
	}

	public static final class Builder {
		private final String packageName;
		private final List<TableSelector> tables = new ArrayList<>();
		private boolean tableSelection;
		private final List<TableOverride> overrides = new ArrayList<>();
		private final List<TypeMapping> typeMappings = new ArrayList<>();
		private Qualification catalog = Qualification.AUTO;
		private Qualification schema = Qualification.AUTO;
		private final List<Path> validationClasspath = new ArrayList<>();

		private Builder(final String packageName) {
			this.packageName = packageName;
		}

		/**
		 * Add a selected literal table name. With no selection, all ordinary tables are
		 * used.
		 */
		public Builder table(final String name) {
			return table(new TableSelector(name));
		}

		public Builder table(final TableSelector value) {
			tableSelection = true;
			tables.add(value);
			return this;
		}

		/**
		 * Replace the selection, including an explicitly empty selection which
		 * generation will reject.
		 */
		public Builder tables(final TableSelector... values) {
			tableSelection = true;
			tables.clear();
			tables.addAll(java.util.Arrays.asList(values));
			return this;
		}

		public Builder override(final TableOverride value) {
			overrides.add(value);
			return this;
		}

		public Builder typeMapping(final DataType type, final String javaType) {
			typeMappings.add(new TypeMapping(type, javaType));
			return this;
		}

		public Builder catalog(final Qualification value) {
			catalog = value;
			return this;
		}

		public Builder schema(final Qualification value) {
			schema = value;
			return this;
		}

		/**
		 * Optional compiled type locations; never implicitly use a consuming project's
		 * output.
		 */
		public Builder validationClasspath(final Path... paths) {
			validationClasspath.addAll(List.of(paths));
			return this;
		}

		public EntityGenerationOptions build() {
			return new EntityGenerationOptions(this);
		}
	}
}
