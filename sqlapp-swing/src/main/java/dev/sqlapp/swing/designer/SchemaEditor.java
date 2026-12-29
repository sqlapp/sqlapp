/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.AbstractNamedObject;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.ExcludeConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.NotNullConstraint;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.ReferenceColumnCollection;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TypeStructure;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.properties.DefinitionGetter;
import dev.sqlapp.data.schemas.properties.StatementGetter;

/**
 * Changes the Schema model and records the opposite of every change, so that
 * undo needs no copy of the model. Invalid input is an
 * {@link IllegalArgumentException} with a message for the user, and leaves the
 * model unchanged.
 */
final class SchemaEditor {
	private static final int HISTORY = 200;

	private record Action(Runnable redo, Runnable undo) {
	}

	/** One entry of the history. */
	static final class Step {
		final String label;
		private final boolean model;
		private final List<Action> actions = new ArrayList<>();
		/** Tables to draw again. */
		final Set<Table> tables = identitySet();

		private Step(final String label, final boolean model) {
			this.label = label;
			this.model = model;
		}

		private void apply(final Runnable redo, final Runnable undo) {
			redo.run();
			actions.add(new Action(redo, undo));
		}

		private void undo() {
			actions.reversed().forEach(action -> action.undo().run());
		}

		private void redo() {
			actions.forEach(action -> action.redo().run());
		}
	}

	/** Objects that are removed together with a table or column. */
	record Dependents(List<ForeignKeyConstraint> foreignKeys, List<Constraint> constraints, List<Index> indexes) {
		boolean isEmpty() {
			return foreignKeys.isEmpty() && constraints.isEmpty() && indexes.isEmpty();
		}

		List<String> describe() {
			final List<String> result = new ArrayList<>();
			foreignKeys.forEach(key -> result.add("Foreign key " + name(key) + " of " + key.getTableName()));
			constraints.forEach(constraint -> result.add((constraint instanceof UniqueConstraint unique
					&& unique.isPrimaryKey() ? "Primary key " : "Constraint ") + name(constraint)));
			indexes.forEach(index -> result.add("Index " + name(index)));
			return result;
		}

		private static String name(final AbstractNamedObject<?> object) {
			return object.getName() == null ? "(without a name)" : object.getName();
		}
	}

	/**
	 * Settings of a foreign key; the columns are pairs in the same order. For a new
	 * key, a missing referencing column ({@code null}) is created.
	 */
	record ForeignKey(String name, List<Column> columns, List<Column> relatedColumns, CascadeRule updateRule,
			CascadeRule deleteRule, boolean virtual) {
	}

	/** Settings of an index. */
	record IndexSpec(String name, List<Column> columns, boolean unique, String remarks) {
	}

	/** Settings of a non-primary unique constraint. */
	record UniqueSpec(String name, List<Column> columns, String remarks) {
	}

	/** Settings of a check constraint. */
	record CheckSpec(String name, String expression, String remarks) {
	}

	private final DbCommonObject<?> root;
	private final Deque<Step> undo = new ArrayDeque<>();
	private final Deque<Step> redo = new ArrayDeque<>();
	/** Last model change of the state on disk; {@code null} for the opened state. */
	private Step saved;
	/** Last model change that was dropped from the history. */
	private Step dropped;
	/** Receives the tables to draw again after every change, undo and redo. */
	Consumer<Set<Table>> changed = tables -> {
	};

	SchemaEditor(final DbCommonObject<?> root) {
		this.root = root;
	}

	static <T> Set<T> identitySet() {
		return Collections.newSetFromMap(new IdentityHashMap<>());
	}

	List<Schema> schemas() {
		return root instanceof Catalog catalog ? new ArrayList<>(catalog.getSchemas()) : List.of((Schema) root);
	}

	List<Table> tables() {
		return DiagramModel.tables(root);
	}

	// ---- history

	private Step run(final String label, final Consumer<Step> change) {
		final Step step = new Step(label, true);
		try {
			change.accept(step);
		} catch (final RuntimeException e) {
			step.undo();
			throw e;
		}
		if (!step.actions.isEmpty())
			push(step);
		return step;
	}

	/** Records a change of positions that was already made. */
	void moved(final String label, final Runnable again, final Runnable back) {
		final Step step = new Step(label, false);
		step.actions.add(new Action(again, back));
		push(step);
	}

	private void push(final Step step) {
		undo.push(step);
		redo.clear();
		if (undo.size() > HISTORY) {
			final Step last = undo.removeLast();
			if (last.model)
				dropped = last;
		}
		changed.accept(step.tables);
	}

	boolean canUndo() {
		return !undo.isEmpty();
	}

	boolean canRedo() {
		return !redo.isEmpty();
	}

	String undoLabel() {
		return undo.isEmpty() ? null : undo.peek().label;
	}

	String redoLabel() {
		return redo.isEmpty() ? null : redo.peek().label;
	}

	Step undo() {
		final Step step = undo.pop();
		step.undo();
		redo.push(step);
		changed.accept(step.tables);
		return step;
	}

	Step redo() {
		final Step step = redo.pop();
		step.redo();
		undo.push(step);
		changed.accept(step.tables);
		return step;
	}

	private Step lastChange() {
		for (final Step step : undo)
			if (step.model)
				return step;
		return dropped;
	}

	/** @return whether the model differs from the state at {@link #saved()} */
	boolean isModified() {
		return lastChange() != saved;
	}

	void saved() {
		saved = lastChange();
	}

	// ---- tables

	Table addTable(final Schema schema, final String name) {
		final Table table = new Table(checkTableName(schema, null, name));
		run("Add table " + table.getName(), step -> {
			step.tables.add(table);
			add(step, schema.getTables(), schema.getTables().size(), table);
		});
		return table;
	}

	/** @return a name such as TABLE_1 that is not used */
	static String newTableName(final Schema schema) {
		int number = 1;
		while (schema.getTables().contains("TABLE_" + number))
			number++;
		return "TABLE_" + number;
	}

	private static String checkTableName(final Schema schema, final Table table, final String text) {
		final String name = checkName(text, "table");
		final Table existing = schema.getTables().get(name);
		if (existing != null && existing != table)
			throw new IllegalArgumentException("Table " + existing.getName() + " already exists.");
		return name;
	}

	private static String checkName(final String text, final String object) {
		if (text == null || text.isBlank())
			throw new IllegalArgumentException("Enter a " + object + " name.");
		return text.strip();
	}

	void renameTable(final Table table, final String text) {
		final String name = checkTableName(table.getParent().getParent(), table, text);
		final String before = table.getName();
		if (name.equals(before))
			return;
		run("Rename table " + before, step -> {
			step.tables.add(table);
			step.apply(() -> table.setName(name), () -> table.setName(before));
		});
	}

	void setTableTexts(final Table table, final String displayName, final String remarks) {
		run("Change table " + table.getName(), step -> {
			set(step, table, table::getDisplayName, table::setDisplayName, blankToNull(displayName));
			set(step, table, table::getRemarks, table::setRemarks, blankToNull(remarks));
		});
	}

	/**
	 * @throws IllegalArgumentException when the designer cannot remove the table
	 */
	Dependents dependents(final Table table) {
		if (table.getPartitionParent() != null
				|| table.getPartitioning() != null && !table.getPartitioning().getPartitionTables().isEmpty())
			throw new IllegalArgumentException(
					"Table " + table.getName() + " belongs to a partitioned table. The designer cannot delete it.");
		for (final Table other : tables())
			if (other != table && other.getInherits().contains(table.getName()))
				throw new IllegalArgumentException("Table " + other.getName() + " inherits " + table.getName()
						+ ". The designer cannot delete it.");
		return new Dependents(referencing(table).stream().filter(key -> key.getTable() != table).toList(), List.of(),
				List.of());
	}

	/** Removes the table and the foreign keys of other tables to it. */
	void deleteTables(final Collection<Table> tables) {
		tables.forEach(this::dependents);
		run(tables.size() == 1 ? "Delete table " + tables.iterator().next().getName()
				: "Delete " + tables.size() + " tables", step -> {
					for (final Table table : tables) {
						referencing(table).forEach(key -> removeForeignKey(step, key));
						// Its own keys must also leave the lists of the tables that they refer to.
						table.getConstraints().getForeignKeyConstraints().forEach(key -> removeForeignKey(step, key));
						step.tables.add(table);
						remove(step, table.getParent(), table);
					}
				});
	}

	/** @return the foreign keys to a table, its own included */
	List<ForeignKeyConstraint> referencing(final Table table) {
		final List<ForeignKeyConstraint> result = new ArrayList<>();
		for (final Table other : tables())
			for (final ForeignKeyConstraint key : other.getConstraints().getForeignKeyConstraints())
				if (key.getRelatedTable() == table)
					result.add(key);
		return result;
	}

	// ---- columns

	Column addColumn(final Table table, final int index, final String text) {
		final Column column = new Column(checkColumnName(table, null, text));
		run("Add column " + column.getName(), step -> {
			step.tables.add(table);
			setType(column, typeNames(table).contains("VARCHAR") ? "VARCHAR(100)" : typeNames(table).getFirst(),
					dialect(table));
			add(step, table.getColumns(), index, column);
		});
		return column;
	}

	static String newColumnName(final Table table) {
		int number = 1;
		while (table.getColumns().contains("COLUMN_" + number))
			number++;
		return "COLUMN_" + number;
	}

	private static String checkColumnName(final Table table, final Column column, final String text) {
		final String name = checkName(text, "column");
		final Column existing = table.getColumns().get(name);
		if (existing != null && existing != column)
			throw new IllegalArgumentException("Column " + existing.getName() + " already exists.");
		return name;
	}

	void renameColumn(final Column column, final String text) {
		final String name = checkColumnName(column.getTable(), column, text);
		final String before = column.getName();
		if (name.equals(before))
			return;
		run("Rename column " + before, step -> {
			step.tables.add(column.getTable());
			step.apply(() -> column.setName(name), () -> column.setName(before));
		});
	}

	/**
	 * @throws IllegalArgumentException when the designer cannot remove the columns
	 */
	Dependents dependents(final Collection<Column> columns) {
		final Set<Column> removed = identitySet();
		removed.addAll(columns);
		final Table table = columns.iterator().next().getTable();
		for (final Column column : columns)
			checkRemovable(table, column);
		final List<ForeignKeyConstraint> foreignKeys = new ArrayList<>();
		for (final ForeignKeyConstraint key : table.getConstraints().getForeignKeyConstraints())
			if (columns.stream().anyMatch(column -> contains(key.getColumns(), column)))
				foreignKeys.add(key);
		for (final ForeignKeyConstraint key : referencing(table))
			if (!foreignKeys.contains(key)
					&& columns.stream().anyMatch(column -> contains(key.getRelatedColumns(), column)))
				foreignKeys.add(key);
		final List<Constraint> constraints = new ArrayList<>();
		for (final Constraint constraint : table.getConstraints()) {
			final ReferenceColumnCollection references = constraint instanceof UniqueConstraint unique
					? unique.getColumns()
					: constraint instanceof ExcludeConstraint exclude ? exclude.getColumns()
							: constraint instanceof NotNullConstraint notNull ? notNull.getColumns() : null;
			if (references != null && columns.stream().anyMatch(column -> contains(references, column)))
				constraints.add(constraint);
		}
		final List<Index> indexes = new ArrayList<>();
		for (final Index index : table.getIndexes())
			if (columns.stream().anyMatch(column -> contains(index.getColumns(), column)
					|| index.getIncludedColumns() != null && contains(index.getIncludedColumns(), column)))
				indexes.add(index);
		return new Dependents(foreignKeys, constraints, indexes);
	}

	private static void checkRemovable(final Table table, final Column column) {
		final Partitioning partitioning = table.getPartitioning();
		if (partitioning != null && (contains(partitioning.getPartitioningColumns(), column)
				|| contains(partitioning.getSubPartitioningColumns(), column)))
			throw new IllegalArgumentException(
					"Column " + column.getName() + " is a partition key. The designer cannot delete it.");
		if (table.getTemporalPeriods().stream()
				.anyMatch(period -> column.getName().equals(period.getStartColumnName())
						|| column.getName().equals(period.getEndColumnName())))
			throw new IllegalArgumentException(
					"Column " + column.getName() + " belongs to a period. The designer cannot delete it.");
	}

	private static boolean contains(final List<Column> columns, final Column column) {
		return columns.stream().anyMatch(other -> other == column || other.getName().equals(column.getName()));
	}

	private static boolean contains(final ReferenceColumnCollection columns, final Column column) {
		return columns != null && columns.stream().anyMatch(
				other -> other.getColumn() == column || column.getName().equals(other.getName()) && !other.isExpression());
	}

	/** Removes columns with the keys, constraints and indexes that use them. */
	void deleteColumns(final Collection<Column> columns) {
		final Dependents dependents = dependents(columns);
		final Table table = columns.iterator().next().getTable();
		run(columns.size() == 1 ? "Delete column " + columns.iterator().next().getName()
				: "Delete " + columns.size() + " columns", step -> {
					step.tables.add(table);
					dependents.foreignKeys().forEach(key -> removeForeignKey(step, key));
					dependents.constraints().forEach(constraint -> remove(step, table.getConstraints(), constraint));
					dependents.indexes().forEach(index -> remove(step, table.getIndexes(), index));
					for (final Column column : columns) {
						final RowValues values = new RowValues(table, column);
						// Values first and last: removing the column also removes them.
						step.apply(() -> {
						}, values::restore);
						remove(step, table.getColumns(), column);
					}
				});
	}

	void moveColumn(final Column column, final int target) {
		final Table table = column.getTable();
		final int from = indexOf(table.getColumns(), column);
		final int to = Math.clamp(target, 0, table.getColumns().size() - 1);
		if (from == to)
			return;
		run("Move column " + column.getName(), step -> {
			step.tables.add(table);
			step.apply(() -> move(table, column, to), () -> move(table, column, from));
		});
	}

	private static void move(final Table table, final Column column, final int to) {
		final RowValues values = new RowValues(table, column);
		table.getColumns().remove(indexOf(table.getColumns(), column));
		table.getColumns().add(to, column);
		values.restore();
	}

	/** The values of one column in the rows of the Schema XML. */
	private static final class RowValues {
		private final Table table;
		private final Column column;
		private final List<Object[]> values = new ArrayList<>();

		RowValues(final Table table, final Column column) {
			this.table = table;
			this.column = column;
			for (int i = 0; i < table.getRows().size(); i++) {
				final Row row = table.getRows().get(i);
				values.add(new Object[] { row.isUnset(column) ? null : row.get(column), row.getRemarks(column),
						row.getOption(column) });
			}
		}

		void clear() {
			for (int i = 0; i < values.size(); i++)
				table.getRows().get(i).put(column, null);
		}

		void restore() {
			for (int i = 0; i < values.size(); i++) {
				final Row row = table.getRows().get(i);
				final Object[] value = values.get(i);
				if (value[0] != null)
					row.put(column, value[0]);
				if (value[1] != null)
					row.putRemarks(column, (String) value[1]);
				if (value[2] != null)
					row.putOption(column, (String) value[2]);
			}
		}
	}

	void setNotNull(final Column column, final boolean notNull) {
		if (!notNull && column.isPrimaryKey())
			throw new IllegalArgumentException("A primary key column is always NOT NULL.");
		change(column, step -> set(step, column.getTable(), column::isNotNull, column::setNotNull, notNull));
	}

	void setDefaultValue(final Column column, final String value) {
		change(column, step -> set(step, column.getTable(), column::getDefaultValue, column::setDefaultValue,
				blankToNull(value)));
	}

	void setDisplayName(final Column column, final String value) {
		change(column, step -> set(step, column.getTable(), column::getDisplayName, column::setDisplayName,
				blankToNull(value)));
	}

	void setRemarks(final Column column, final String value) {
		change(column,
				step -> set(step, column.getTable(), column::getRemarks, column::setRemarks, blankToNull(value)));
	}

	void setLength(final Column column, final Long length) {
		checkSize(column, length);
		change(column, step -> set(step, column.getTable(), column::getLength, column::setLength, length));
	}

	void setScale(final Column column, final Integer scale) {
		checkSize(column, scale);
		change(column, step -> set(step, column.getTable(), column::getScale, column::setScale, scale));
	}

	private static void checkSize(final Column column, final Number value) {
		if (value == null)
			return;
		if (value.longValue() < 0)
			throw new IllegalArgumentException("Enter a positive number.");
		// Schema XML does not store a length for a type that the dialect does not know.
		if (column.getDataType() == DataType.OTHER)
			throw new IllegalArgumentException(
					"For this type, write the length in the type, such as " + typeName(column) + "(10).");
	}

	private void change(final Column column, final Consumer<Step> change) {
		run("Change column " + column.getName(), change);
	}

	/** Sets a type such as INT, VARCHAR(30) or the name of a type of the product. */
	void setType(final Column column, final String text) {
		if (text == null || text.isBlank())
			throw new IllegalArgumentException("Enter a data type.");
		if (text.strip().equals(typeName(column)))
			return;
		final Table table = column.getTable();
		final TypeSnapshot before = typeSnapshot(column);
		run("Change type of " + column.getName(), step -> {
			step.tables.add(table);
			// Setting a type converts the values of the rows, so they are put back after it.
			final RowValues values = new RowValues(table, column);
			final Runnable back = () -> {
				values.clear();
				restore(column, before);
				values.restore();
			};
			step.apply(() -> {
				values.clear();
				setType(column, text.strip(), dialect(table));
				try {
					values.restore();
				} catch (final RuntimeException e) {
					back.run();
					throw new IllegalArgumentException("The rows of " + table.getName()
							+ " have values that cannot be converted to " + text.strip() + ".", e);
				}
			}, back);
		});
	}

	private static final List<SchemaProperties> TYPE_PROPERTIES = List.of(SchemaProperties.DATA_TYPE_NAME,
			SchemaProperties.DATA_TYPE, SchemaProperties.LENGTH, SchemaProperties.OCTET_LENGTH, SchemaProperties.SCALE,
			SchemaProperties.IDENTITY, SchemaProperties.CHARACTER_SEMANTICS, SchemaProperties.ARRAY_DIMENSION,
			SchemaProperties.ARRAY_DIMENSION_LOWER_BOUND, SchemaProperties.ARRAY_DIMENSION_UPPER_BOUND,
			SchemaProperties.VALUES, SchemaProperties.TYPE_STRUCTURE, SchemaProperties.VECTOR_ELEMENT_DATA_TYPE,
			SchemaProperties.VECTOR_DIMENSION);

	private record TypeSnapshot(Map<SchemaProperties, Object> properties, String domainSchemaName, String domainName,
			String domainColumnName, DomainReferenceSemantics domainReferenceSemantics) {
	}

	private static TypeSnapshot typeSnapshot(final Column column) {
		final Map<SchemaProperties, Object> result = new LinkedHashMap<>();
		TYPE_PROPERTIES.forEach(property -> result.put(property, property.getValue(column)));
		return new TypeSnapshot(result, column.getDomainSchemaName(), column.getDomainName(),
				column.getDomainColumnName(), column.getDomainReferenceSemantics());
	}

	private static void restore(final Column column, final TypeSnapshot snapshot) {
		// Setting the name can derive the other properties, so it comes first.
		snapshot.properties().forEach((property, value) -> {
			if (!Objects.equals(property.getValue(column), value))
				property.setValue(column, value);
		});
		column.setDomainSchemaName(snapshot.domainSchemaName());
		column.setDomainName(snapshot.domainName());
		column.setDomainColumnName(snapshot.domainColumnName());
		column.setDomainReferenceSemantics(snapshot.domainReferenceSemantics());
	}

	private static void setType(final Column column, final String text, final Dialect dialect) {
		final DataType before = column.getDataType();
		final Long length = column.getLength();
		final Integer scale = column.getScale();
		// Replacing a Type or Domain reference with a plain type clears the reference
		// so that the column does not keep conflicting bindings.
		column.setTypeStructure(null);
		column.setDomain(null);
		column.setDomainReferenceSemantics(null);
		column.setVectorElementDataType(null);
		column.setVectorDimension(null);
		column.setArrayDimension(0);
		column.setLength((Number) null);
		column.setScale((Number) null);
		column.setOctetLength((Number) null);
		dialect.setDbType(text, null, null, column);
		final DataType after = column.getDataType();
		if (after == DataType.OTHER) {
			// Keep the text as it was entered, its length included.
			column.setLength((Number) null);
			column.setScale((Number) null);
			column.setDataTypeName(text);
		} else if (length != null && (column.getLength() == null || column.getLength() < length) && before != null
				&& after != null && !after.isDateTime() && before.getMetaTtype() == after.getMetaTtype()
				&& !text.contains("(")) {
			// VARCHAR(100) to CHAR keeps 100 rather than the default length.
			dialect.setDbType(text, length, scale, column);
		}
	}

	/** @return the type without length, such as VARCHAR, INT[] or a referenced Type/Domain name */
	static String typeName(final Column column) {
		final String referenced = namedTypeName(column);
		final String name = referenced != null ? referenced
				: column.getDataTypeName() != null ? column.getDataTypeName()
						: column.getDataType() != null ? column.getDataType().getTypeName()
								: column.getTypeStructure() != null ? column.getTypeStructure().toString() : "";
		return name + (name.contains("[") ? "" : "[]".repeat(Math.max(0, column.getArrayDimension())));
	}

	private static String namedTypeName(final Column column) {
		final TypeStructure structure = column.getTypeStructure();
		if (structure != null && structure.kind() == TypeStructure.Kind.TYPE) {
			final TypeStructure.NamedTypeName ref = structure.namedType();
			return qualifyIfOtherSchema(column, ref.schemaName(), ref.name());
		}
		if (column.getDomainName() != null && !column.getDomainName().isEmpty()) {
			final String domain = qualifyIfOtherSchema(column, column.getDomainSchemaName(), column.getDomainName());
			return column.getDomainColumnName() == null || column.getDomainColumnName().isEmpty() ? domain
					: domain + "." + column.getDomainColumnName();
		}
		return null;
	}

	private static String qualifyIfOtherSchema(final Column column, final String targetSchema, final String name) {
		if (targetSchema == null || targetSchema.isEmpty())
			return name;
		final Table table = column.getTable();
		final Schema owner = table == null ? null : table.getAncestor(Schema.class);
		final String ownerSchema = owner != null ? owner.getName()
				: table != null ? table.getSchemaName() : column.getSchemaName();
		return targetSchema.equals(ownerSchema) ? name : targetSchema + "." + name;
	}

	/** @return the types to offer, for the database product of the Schema if known */
	static List<String> typeNames(final Table table) {
		final Dialect dialect = dialect(table);
		final List<String> result = new ArrayList<>();
		for (final DataType type : DataType.values()) {
			if (type != DataType.OTHER && dialect.getDbDataTypes().getDbTypeStrict(type) != null) {
				final String name = dialect.getDbDataTypes().getDbTypeStrict(type).getTypeName();
				if (name != null && !result.contains(name))
					result.add(name);
			}
		}
		Collections.sort(result);
		return result;
	}

	private static Dialect dialect(final Table table) {
		return table.getDialect() == null ? DialectResolver.getInstance().getDefaultDialect() : table.getDialect();
	}

	// ---- keys

	/** Sets the columns of the primary key in this order; none removes the key. */
	void setPrimaryKey(final Table table, final List<Column> columns) {
		final UniqueConstraint key = table.getConstraints().getPrimaryKeyConstraint();
		run("Change primary key of " + table.getName(), step -> {
			step.tables.add(table);
			if (columns.isEmpty()) {
				if (key != null)
					remove(step, table.getConstraints(), key);
				return;
			}
			if (key == null) {
				add(step, table.getConstraints(), 0,
						new UniqueConstraint(constraintName("PK_" + table.getName(), table), true,
								columns.toArray(Column[]::new)));
			} else {
				final List<ReferenceColumn> before = List.copyOf(key.getColumns());
				final List<ReferenceColumn> after = columns.stream()
						.map(column -> before.stream().filter(other -> column.getName().equals(other.getName()))
								.findFirst().orElseGet(() -> new ReferenceColumn(column)))
						.toList();
				step.apply(() -> replace(key, after), () -> replace(key, before));
			}
			for (final Column column : columns)
				set(step, table, column::isNotNull, column::setNotNull, true);
		});
	}

	private static void replace(final UniqueConstraint key, final List<ReferenceColumn> columns) {
		key.getColumns().clear();
		key.getColumns().addAll(columns);
	}

	/** Proposes the primary key of the parent and columns with matching names. */
	ForeignKey proposeForeignKey(final Table child, final Table parent) {
		final UniqueConstraint key = parent.getConstraints().getPrimaryKeyConstraint();
		final List<Column> related = new ArrayList<>();
		if (key != null)
			for (final ReferenceColumn reference : key.getColumns())
				related.add(parent.getColumns().get(reference.getName()));
		final List<Column> columns = new ArrayList<>();
		for (final Column column : related) {
			Column found = null;
			for (final String name : List.of(singular(parent.getName()) + "_" + column.getName(),
					parent.getName() + "_" + column.getName(), column.getName())) {
				final Column candidate = child.getColumns().get(name);
				// The ID of a table is rarely the ID of the referenced table.
				if (found == null && candidate != null && candidate != column
						&& (related.size() > 1 || !isOnlyKey(child, candidate)))
					found = candidate;
			}
			columns.add(found);
		}
		return new ForeignKey(constraintName("FK_" + child.getName() + "_" + parent.getName(), child), columns, related,
				null, null, false);
	}

	private static boolean isOnlyKey(final Table table, final Column column) {
		final UniqueConstraint key = table.getConstraints().getPrimaryKeyConstraint();
		return key != null && key.getColumns().size() == 1 && column.getName().equals(key.getColumns().get(0).getName());
	}

	private static String singular(final String name) {
		return name.length() > 2 && name.matches("(?i).*[^s]s") ? name.substring(0, name.length() - 1) : name;
	}

	/** @return the name of the column that is created for a referenced column */
	static String newColumnName(final Table child, final Column related) {
		if (!child.getColumns().contains(related.getName()))
			return related.getName();
		final String name = singular(related.getTable().getName()) + "_" + related.getName();
		String result = name;
		for (int number = 2; child.getColumns().contains(result); number++)
			result = name + "_" + number;
		return result;
	}

	static ForeignKey settings(final ForeignKeyConstraint key) {
		final Table parent = key.getRelatedTable();
		return new ForeignKey(key.getName(), List.copyOf(key.getColumns()),
				key.getRelatedColumns().stream()
						.map(column -> parent == null ? column.getColumn() : parent.getColumns().get(column.getName()))
						.toList(),
				key.getUpdateRule(), key.getDeleteRule(), key.isVirtual());
	}

	/** @return problems that do not prevent the foreign key */
	static List<String> warnings(final ForeignKey key) {
		final List<String> result = new ArrayList<>();
		for (int i = 0; i < key.columns().size(); i++) {
			final Column column = key.columns().get(i);
			final Column related = key.relatedColumns().get(i);
			if (column != null && related != null && (column.getDataType() != related.getDataType()
					|| !Objects.equals(column.getLength(), related.getLength())
					|| !Objects.equals(namedTypeName(column), namedTypeName(related))))
				result.add(column.getName() + " and " + related.getName() + " have different types.");
		}
		return result;
	}

	static void check(final Table child, final ForeignKeyConstraint current, final ForeignKey key) {
		checkName(key.name(), "foreign key");
		if (key.columns().isEmpty() || current != null && key.columns().stream().anyMatch(Objects::isNull)
				|| key.relatedColumns().stream().anyMatch(Objects::isNull))
			throw new IllegalArgumentException("Choose a column for each column of the referenced table.");
		final List<String> used = key.columns().stream().filter(Objects::nonNull).map(Column::getName).toList();
		if (used.stream().distinct().count() != used.size()
				|| key.relatedColumns().stream().map(Column::getName).distinct().count() != key.columns().size())
			throw new IllegalArgumentException("Use each column only once.");
		for (final Constraint constraint : child.getConstraints())
			if (constraint != current && key.name().strip().equalsIgnoreCase(constraint.getName()))
				throw new IllegalArgumentException("Constraint " + constraint.getName() + " already exists.");
	}

	ForeignKeyConstraint addForeignKey(final Table child, final Table parent, final ForeignKey key) {
		check(child, null, key);
		final ForeignKeyConstraint constraint = new ForeignKeyConstraint(key.name().strip());
		run("Add foreign key " + constraint.getName(), step -> {
			step.tables.add(child);
			step.tables.add(parent);
			final List<Column> columns = new ArrayList<>();
			for (int i = 0; i < key.columns().size(); i++) {
				Column column = key.columns().get(i);
				if (column == null) {
					final Column related = key.relatedColumns().get(i);
					column = new Column(newColumnName(child, related));
					restore(column, typeSnapshot(related));
					column.setIdentity(false);
					add(step, child.getColumns(), child.getColumns().size(), column);
				}
				columns.add(column);
			}
			constraint.setColumns(columns);
			constraint.setRelatedColumns(key.relatedColumns().toArray(Column[]::new));
			constraint.setUpdateRule(key.updateRule());
			constraint.setDeleteRule(key.deleteRule());
			constraint.setVirtual(key.virtual());
			step.apply(() -> child.getConstraints().add(child.getConstraints().size(), constraint),
					() -> detach(constraint, parent));
		});
		return constraint;
	}

	void changeForeignKey(final ForeignKeyConstraint constraint, final ForeignKey key) {
		final Table child = constraint.getTable();
		check(child, constraint, key);
		final ForeignKey before = settings(constraint);
		run("Change foreign key " + constraint.getName(), step -> {
			step.tables.add(child);
			set(step, child, constraint::getName, constraint::setName, key.name().strip());
			set(step, child, constraint::getUpdateRule, constraint::setUpdateRule, key.updateRule());
			set(step, child, constraint::getDeleteRule, constraint::setDeleteRule, key.deleteRule());
			set(step, child, constraint::isVirtual, constraint::setVirtual, key.virtual());
			if (!names(before.columns()).equals(names(key.columns()))
					|| !names(before.relatedColumns()).equals(names(key.relatedColumns())))
				step.apply(() -> columns(constraint, key), () -> columns(constraint, before));
		});
	}

	private static List<String> names(final List<Column> columns) {
		return columns.stream().map(column -> column == null ? null : column.getName()).toList();
	}

	private static void columns(final ForeignKeyConstraint constraint, final ForeignKey key) {
		constraint.setColumns(key.columns());
		constraint.setRelatedColumns(key.relatedColumns().toArray(Column[]::new));
	}

	void deleteForeignKey(final ForeignKeyConstraint key) {
		run("Delete foreign key " + key.getName(), step -> removeForeignKey(step, key));
	}

	private static void removeForeignKey(final Step step, final ForeignKeyConstraint key) {
		final Table child = key.getTable();
		final Table parent = key.getRelatedTable();
		final int index = indexOf(child.getConstraints(), key);
		step.tables.add(child);
		if (parent != null)
			step.tables.add(parent);
		step.apply(() -> detach(key, parent), () -> child.getConstraints().add(index, key));
	}

	private static void detach(final ForeignKeyConstraint key, final Table parent) {
		final var constraints = key.getParent();
		constraints.remove(indexOf(constraints, key));
		if (parent != null)
			parent.getChildRelations().removeIf(other -> other == key);
	}

	/** Constraint names are unique in a schema for some database products. */
	private static String constraintName(final String name, final Table table) {
		String result = name;
		for (int number = 2; isUsed(result, table); number++)
			result = name + "_" + number;
		return result;
	}

	private static boolean isUsed(final String name, final Table table) {
		for (final Table other : table.getParent())
			for (final Constraint constraint : other.getConstraints())
				if (name.equalsIgnoreCase(constraint.getName()))
					return true;
		return false;
	}

	// ---- indexes, unique and check constraints

	private static String indexName(final String name, final Table table) {
		String result = name;
		for (int number = 2; isIndexUsed(result, table); number++)
			result = name + "_" + number;
		return result;
	}

	private static boolean isIndexUsed(final String name, final Table table) {
		for (final Table other : table.getParent())
			for (final Index index : other.getIndexes())
				if (name.equalsIgnoreCase(index.getName()))
					return true;
		return false;
	}

	IndexSpec proposeIndex(final Table table) {
		final List<Column> columns = table.getColumns().isEmpty() ? List.of() : List.of(table.getColumns().getFirst());
		return new IndexSpec(indexName("IX_" + table.getName(), table), columns, false, null);
	}

	static IndexSpec settings(final Index index) {
		final Table table = index.getTable();
		final List<Column> columns = new ArrayList<>();
		for (final ReferenceColumn ref : index.getColumns()) {
			final Column column = table == null ? ref.getColumn() : table.getColumns().get(ref.getName());
			if (column != null)
				columns.add(column);
		}
		return new IndexSpec(index.getName(), columns, index.isUnique(), index.getRemarks());
	}

	static void check(final Table table, final Index current, final IndexSpec spec) {
		final String name = checkName(spec.name(), "index");
		if (spec.columns() == null || spec.columns().isEmpty() || spec.columns().stream().anyMatch(Objects::isNull))
			throw new IllegalArgumentException("Choose at least one column for the index.");
		if (spec.columns().stream().map(Column::getName).distinct().count() != spec.columns().size())
			throw new IllegalArgumentException("Use each column only once.");
		for (final Index other : table.getIndexes())
			if (other != current && name.equalsIgnoreCase(other.getName()))
				throw new IllegalArgumentException("Index " + other.getName() + " already exists.");
	}

	Index addIndex(final Table table, final IndexSpec spec) {
		check(table, null, spec);
		final Index index = new Index(spec.name().strip());
		index.setUnique(spec.unique());
		index.setRemarks(blankToNull(spec.remarks()));
		spec.columns().forEach(column -> index.getColumns().add(column));
		run("Add index " + index.getName(), step -> {
			step.tables.add(table);
			add(step, table.getIndexes(), table.getIndexes().size(), index);
		});
		return index;
	}

	void changeIndex(final Index index, final IndexSpec spec) {
		final Table table = index.getTable();
		check(table, index, spec);
		final List<ReferenceColumn> before = List.copyOf(index.getColumns());
		final List<ReferenceColumn> after = spec.columns().stream()
				.map(column -> before.stream().filter(other -> column.getName().equals(other.getName())).findFirst()
						.orElseGet(() -> new ReferenceColumn(column)))
				.toList();
		run("Change index " + index.getName(), step -> {
			step.tables.add(table);
			set(step, table, index::getName, index::setName, spec.name().strip());
			set(step, table, index::isUnique, index::setUnique, spec.unique());
			set(step, table, index::getRemarks, index::setRemarks, blankToNull(spec.remarks()));
			if (!sameReferenceColumns(before, after))
				step.apply(() -> replace(index.getColumns(), after), () -> replace(index.getColumns(), before));
		});
	}

	void deleteIndex(final Index index) {
		final Table table = index.getTable();
		run("Delete index " + index.getName(), step -> {
			step.tables.add(table);
			remove(step, table.getIndexes(), index);
		});
	}

	UniqueSpec proposeUniqueConstraint(final Table table) {
		final List<Column> columns = table.getColumns().isEmpty() ? List.of() : List.of(table.getColumns().getFirst());
		return new UniqueSpec(constraintName("UQ_" + table.getName(), table), columns, null);
	}

	static UniqueSpec settings(final UniqueConstraint constraint) {
		final Table table = constraint.getTable();
		final List<Column> columns = new ArrayList<>();
		for (final ReferenceColumn ref : constraint.getColumns()) {
			final Column column = table == null ? ref.getColumn() : table.getColumns().get(ref.getName());
			if (column != null)
				columns.add(column);
		}
		return new UniqueSpec(constraint.getName(), columns, constraint.getRemarks());
	}

	static void check(final Table table, final UniqueConstraint current, final UniqueSpec spec) {
		final String name = checkName(spec.name(), "unique constraint");
		if (spec.columns() == null || spec.columns().isEmpty() || spec.columns().stream().anyMatch(Objects::isNull))
			throw new IllegalArgumentException("Choose at least one column for the unique constraint.");
		if (spec.columns().stream().map(Column::getName).distinct().count() != spec.columns().size())
			throw new IllegalArgumentException("Use each column only once.");
		for (final Constraint other : table.getConstraints())
			if (other != current && name.equalsIgnoreCase(other.getName()))
				throw new IllegalArgumentException("Constraint " + other.getName() + " already exists.");
	}

	UniqueConstraint addUniqueConstraint(final Table table, final UniqueSpec spec) {
		check(table, null, spec);
		final UniqueConstraint constraint = new UniqueConstraint(spec.name().strip(), false,
				spec.columns().toArray(Column[]::new));
		constraint.setRemarks(blankToNull(spec.remarks()));
		run("Add unique constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			add(step, table.getConstraints(), table.getConstraints().size(), constraint);
		});
		return constraint;
	}

	void changeUniqueConstraint(final UniqueConstraint constraint, final UniqueSpec spec) {
		if (constraint.isPrimaryKey())
			throw new IllegalArgumentException("Edit the primary key in the column list.");
		final Table table = constraint.getTable();
		check(table, constraint, spec);
		final List<ReferenceColumn> before = List.copyOf(constraint.getColumns());
		final List<ReferenceColumn> after = spec.columns().stream()
				.map(column -> before.stream().filter(other -> column.getName().equals(other.getName())).findFirst()
						.orElseGet(() -> new ReferenceColumn(column)))
				.toList();
		run("Change unique constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			set(step, table, constraint::getName, constraint::setName, spec.name().strip());
			set(step, table, constraint::getRemarks, constraint::setRemarks, blankToNull(spec.remarks()));
			if (!sameReferenceColumns(before, after))
				step.apply(() -> replace(constraint.getColumns(), after),
						() -> replace(constraint.getColumns(), before));
		});
	}

	void deleteUniqueConstraint(final UniqueConstraint constraint) {
		if (constraint.isPrimaryKey())
			throw new IllegalArgumentException("Remove the primary key in the column list.");
		final Table table = constraint.getTable();
		run("Delete unique constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			remove(step, table.getConstraints(), constraint);
		});
	}

	CheckSpec proposeCheckConstraint(final Table table) {
		return new CheckSpec(constraintName("CK_" + table.getName(), table), "", null);
	}

	static CheckSpec settings(final CheckConstraint constraint) {
		return new CheckSpec(constraint.getName(), constraint.getExpression(), constraint.getRemarks());
	}

	static void check(final Table table, final CheckConstraint current, final CheckSpec spec) {
		final String name = checkName(spec.name(), "check constraint");
		if (spec.expression() == null || spec.expression().isBlank())
			throw new IllegalArgumentException("Enter a check expression.");
		for (final Constraint other : table.getConstraints())
			if (other != current && name.equalsIgnoreCase(other.getName()))
				throw new IllegalArgumentException("Constraint " + other.getName() + " already exists.");
	}

	CheckConstraint addCheckConstraint(final Table table, final CheckSpec spec) {
		check(table, null, spec);
		final CheckConstraint constraint = new CheckConstraint(spec.name().strip(), spec.expression().strip());
		constraint.setRemarks(blankToNull(spec.remarks()));
		run("Add check constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			add(step, table.getConstraints(), table.getConstraints().size(), constraint);
		});
		return constraint;
	}

	void changeCheckConstraint(final CheckConstraint constraint, final CheckSpec spec) {
		final Table table = constraint.getTable();
		check(table, constraint, spec);
		run("Change check constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			set(step, table, constraint::getName, constraint::setName, spec.name().strip());
			set(step, table, constraint::getExpression, constraint::setExpression, spec.expression().strip());
			set(step, table, constraint::getRemarks, constraint::setRemarks, blankToNull(spec.remarks()));
		});
	}

	void deleteCheckConstraint(final CheckConstraint constraint) {
		final Table table = constraint.getTable();
		run("Delete check constraint " + constraint.getName(), step -> {
			step.tables.add(table);
			remove(step, table.getConstraints(), constraint);
		});
	}

	private static boolean sameReferenceColumns(final List<ReferenceColumn> before, final List<ReferenceColumn> after) {
		if (before.size() != after.size())
			return false;
		for (int i = 0; i < before.size(); i++)
			if (!Objects.equals(before.get(i).getName(), after.get(i).getName()))
				return false;
		return true;
	}

	private static void replace(final ReferenceColumnCollection target, final List<ReferenceColumn> columns) {
		target.clear();
		target.addAll(columns);
	}

	// ---- information for the user

	/** @return incomplete definitions, which can still be saved */
	List<String> problems() {
		final List<String> result = new ArrayList<>();
		for (final Schema schema : schemas()) {
			final Map<String, String> names = new java.util.HashMap<>();
			for (final Table table : schema.getTables()) {
				final String other = names.put(table.getName().toLowerCase(java.util.Locale.ROOT), table.getName());
				if (other != null)
					result.add(table.getName() + ": differs from " + other + " only in upper and lower case");
			}
		}
		for (final Table table : tables()) {
			if (table.getColumns().isEmpty()) {
				result.add(table.getName() + ": no columns");
				continue;
			}
			if (table.getConstraints().getPrimaryKeyConstraint() == null)
				result.add(table.getName() + ": no primary key");
			for (final Column column : table.getColumns())
				if (typeName(column).isEmpty())
					result.add(table.getName() + "." + column.getName() + ": no data type");
			for (final ForeignKeyConstraint key : table.getConstraints().getForeignKeyConstraints()) {
				if (key.getRelatedTable() == null)
					result.add(table.getName() + ": foreign key " + key.getName() + " refers to a missing table "
							+ key.getRelatedTableName());
				else {
					warnings(settings(key))
							.forEach(warning -> result.add(table.getName() + ": " + key.getName() + ": " + warning));
					if (!key.isVirtual() && !isUnique(key))
						result.add(table.getName() + ": " + key.getName() + ": the columns of "
								+ key.getRelatedTableName() + " are not a primary or unique key");
				}
			}
		}
		return result;
	}

	private static boolean isUnique(final ForeignKeyConstraint key) {
		final Set<String> columns = new java.util.HashSet<>();
		key.getRelatedColumns().forEach(column -> columns.add(column.getName()));
		final Table parent = key.getRelatedTable();
		return parent.getConstraints().getUniqueConstraints().stream().anyMatch(unique -> has(unique.getColumns(), columns))
				|| parent.getIndexes().stream()
						.anyMatch(index -> index.isUnique() && has(index.getColumns(), columns));
	}

	private static boolean has(final ReferenceColumnCollection columns, final Set<String> names) {
		return columns.size() == names.size() && columns.stream().allMatch(column -> names.contains(column.getName()));
	}

	/** @return objects whose SQL text has the word; renaming does not change them */
	List<String> sqlTextWith(final String name) {
		final Pattern word = Pattern.compile("(?<![\\w$#])" + Pattern.quote(name) + "(?![\\w$#])",
				Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
		final List<String> result = new ArrayList<>();
		((DbObject<?>) root).applyAll(object -> {
			boolean found = false;
			if (object instanceof DefinitionGetter getter)
				found = matches(word, getter.getDefinition());
			if (!found && object instanceof StatementGetter getter)
				found = matches(word, getter.getStatement());
			if (!found && object instanceof CheckConstraint check)
				found = check.getExpression() != null && word.matcher(check.getExpression()).find();
			if (found && object instanceof AbstractNamedObject<?> named && named.getName() != null
					&& !result.contains(named.getName()))
				result.add(named.getName());
		});
		return result;
	}

	private static boolean matches(final Pattern word, final List<String> lines) {
		return lines != null && lines.stream().anyMatch(line -> line != null && word.matcher(line).find());
	}

	// ---- helpers

	private static String blankToNull(final String value) {
		return value == null || value.isBlank() ? null : value;
	}

	private static <V> void set(final Step step, final Table table, final Supplier<V> getter, final Consumer<V> setter,
			final V value) {
		final V before = getter.get();
		if (Objects.equals(before, value))
			return;
		step.tables.add(table);
		step.apply(() -> setter.accept(value), () -> setter.accept(before));
	}

	private static <T> void add(final Step step, final List<T> list, final int index, final T element) {
		step.apply(() -> list.add(index, element), () -> list.remove(indexOf(list, element)));
	}

	private static <T> void remove(final Step step, final List<T> list, final T element) {
		final int index = indexOf(list, element);
		step.apply(() -> list.remove(indexOf(list, element)), () -> list.add(index, element));
	}

	/** Elements are compared by identity; equals() compares the whole content. */
	private static int indexOf(final List<?> list, final Object element) {
		for (int i = 0; i < list.size(); i++)
			if (list.get(i) == element)
				return i;
		throw new IllegalStateException("The object is not in the Schema: " + element);
	}
}
