/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.AbstractColumn;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.NamedTypeReferenceKind;
import dev.sqlapp.data.schemas.NamedTypeReferenceResolution;
import dev.sqlapp.data.schemas.NamedTypeReferenceStatus;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;

/**
 * Shared stable topological ordering and cycle/surviving-reference validation
 * for named Type and Domain dependencies in DDL generation.
 */
public final class NamedTypeDependencyOrder {

	private NamedTypeDependencyOrder() {
	}

	/**
	 * Sorts Type and Domain objects in creation order (referenced target before
	 * consumer), preserving baseline input order for independent objects.
	 * Throws {@link IllegalStateException} with the full qualified cycle path on
	 * cyclic dependencies.
	 */
	public static List<AbstractSchemaObject<?>> sortForCreate(final List<? extends AbstractSchemaObject<?>> objects) {
		if (objects == null || objects.isEmpty()) {
			return List.of();
		}
		final Map<AbstractSchemaObject<?>, Integer> baselineIndex = new IdentityHashMap<>();
		for (int i = 0; i < objects.size(); i++) {
			baselineIndex.put(objects.get(i), i);
		}
		final Map<AbstractSchemaObject<?>, List<AbstractSchemaObject<?>>> deps = new IdentityHashMap<>();
		final Set<AbstractSchemaObject<?>> inSet = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		inSet.addAll(objects);
		for (final AbstractSchemaObject<?> obj : objects) {
			final List<AbstractSchemaObject<?>> targets = referencedTargetsInSet(obj, inSet);
			targets.sort(java.util.Comparator.comparingInt(baselineIndex::get));
			deps.put(obj, targets);
		}
		return stableTopologicalSort(objects, deps);
	}

	/**
	 * Returns true if any Type in the schema has a named Type or Domain reference
	 * on any of its attributes.
	 */
	public static boolean hasNamedTypeReferences(final Schema schema) {
		if (schema == null) {
			return false;
		}
		for (final Type type : schema.getTypes()) {
			for (final TypeColumn col : type.getColumns()) {
				if (col.inspectNamedTypeReference().isValidBinding()) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Returns true if any Type or Table in the catalog references a Type or Domain
	 * in a different schema.
	 */
	public static boolean hasCrossSchemaNamedTypeReferences(final Catalog catalog) {
		if (catalog == null || catalog.getSchemas().size() <= 1) {
			return false;
		}
		for (final Schema schema : catalog.getSchemas()) {
			for (final Type type : schema.getTypes()) {
				for (final TypeColumn col : type.getColumns()) {
					if (isCrossSchemaReference(schema, col)) {
						return true;
					}
				}
			}
			for (final Table table : schema.getTables()) {
				for (final Column col : table.getColumns()) {
					if (isCrossSchemaReference(schema, col)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean isCrossSchemaReference(final Schema ownerSchema, final AbstractColumn<?> col) {
		final NamedTypeReferenceResolution res = col.inspectNamedTypeReference();
		if (!res.isValidBinding() || res.status() != NamedTypeReferenceStatus.RESOLVED) {
			return false;
		}
		final Schema targetSchema = res.target().getAncestor(Schema.class);
		return targetSchema != null && targetSchema != ownerSchema;
	}

	/**
	 * Orders schema-level or catalog-level diff operations so that:
	 * <ul>
	 * <li>Any newly created Type/Domain precedes operations that introduce a
	 * reference to it (CREATE or ALTER).</li>
	 * <li>Any operation that releases an original reference to a dropped
	 * Type/Domain (DROP of owner, or ALTER of owner) precedes DROP of that
	 * Type/Domain.</li>
	 * <li>A surviving reference to a dropped Type/Domain fails with an actionable
	 * error.</li>
	 * </ul>
	 */
	public static List<SqlOperation> orderDiffOperations(final Schema original, final Schema target,
			final List<SqlOperation> operations) {
		return orderDiffOperations(original == null ? List.of() : List.of(original),
				target == null ? List.of() : List.of(target), operations);
	}

	public static List<SqlOperation> orderDiffOperations(final Catalog original, final Catalog target,
			final List<SqlOperation> operations) {
		return orderDiffOperations(original == null ? List.of() : original.getSchemas(),
				target == null ? List.of() : target.getSchemas(), operations);
	}

	public static List<SqlOperation> orderDiffOperations(final java.util.Collection<Schema> originalSchemas,
			final java.util.Collection<Schema> targetSchemas, final List<SqlOperation> operations) {
		return orderDiffOperationsInternal(
				originalSchemas == null ? List.of() : new ArrayList<>(originalSchemas),
				targetSchemas == null ? List.of() : new ArrayList<>(targetSchemas), operations);
	}

	private static List<SqlOperation> orderDiffOperationsInternal(final List<Schema> originalSchemas,
			final List<Schema> targetSchemas, final List<SqlOperation> operations) {
		if (operations == null || operations.isEmpty()) {
			return operations == null ? List.of() : operations;
		}
		// Identify dropped Types/Domains and created Types/Domains in the operation list
		final Map<AbstractSchemaObject<?>, List<SqlOperation>> dropOpsByTarget = new IdentityHashMap<>();
		final Map<AbstractSchemaObject<?>, List<SqlOperation>> createOpsByTarget = new IdentityHashMap<>();
		final Map<AbstractSchemaObject<?>, List<SqlOperation>> ownerDropOps = new IdentityHashMap<>();
		final Map<Type, List<SqlOperation>> typeReplaceOps = new IdentityHashMap<>();
		final Map<AbstractColumn<?>, List<SqlOperation>> columnAlterOps = new IdentityHashMap<>();
		final Map<AbstractSchemaObject<?>, List<SqlOperation>> opsByTargetOwner = new IdentityHashMap<>();

		for (final SqlOperation op : operations) {
			if (op.getSqlType() == SqlType.COMMENT) {
				continue;
			}
			final Object orig = op.getOriginal();
			final Object tgt = op.getTarget();
			final Object createdObj = op.getSqlType() == SqlType.CREATE ? (tgt != null ? tgt : orig) : null;
			if (op.getSqlType() == SqlType.DROP && (orig instanceof Type || orig instanceof Domain)) {
				dropOpsByTarget.computeIfAbsent((AbstractSchemaObject<?>) orig, k -> new ArrayList<>()).add(op);
			}
			if (createdObj instanceof Type || createdObj instanceof Domain) {
				createOpsByTarget.computeIfAbsent((AbstractSchemaObject<?>) createdObj, k -> new ArrayList<>()).add(op);
			}
			if (op.getSqlType() == SqlType.DROP && (orig instanceof Table || orig instanceof Type)) {
				ownerDropOps.computeIfAbsent((AbstractSchemaObject<?>) orig, k -> new ArrayList<>()).add(op);
			} else if (op.getSqlType() == SqlType.ALTER && orig instanceof AbstractColumn<?> col) {
				columnAlterOps.computeIfAbsent(col, k -> new ArrayList<>()).add(op);
			} else if (op.getSqlType() == SqlType.CREATE && orig instanceof Type origType
					&& tgt instanceof Type) {
				typeReplaceOps.computeIfAbsent(origType, k -> new ArrayList<>()).add(op);
			}
			final Object targetSideObj = op.getSqlType() == SqlType.CREATE ? createdObj : tgt;
			if (targetSideObj instanceof Table || targetSideObj instanceof Type) {
				opsByTargetOwner.computeIfAbsent((AbstractSchemaObject<?>) targetSideObj, k -> new ArrayList<>())
						.add(op);
			} else if (targetSideObj instanceof AbstractColumn<?> col) {
				final AbstractSchemaObject<?> owner = ownerObject(col);
				if (owner != null) {
					opsByTargetOwner.computeIfAbsent(owner, k -> new ArrayList<>()).add(op);
				}
			}
		}

		if (dropOpsByTarget.isEmpty() && createOpsByTarget.isEmpty()) {
			return operations;
		}

		// Map target schemas by name for surviving-reference checks
		final Map<String, Schema> targetSchemaMap = new LinkedHashMap<>();
		for (final Schema s : targetSchemas) {
			targetSchemaMap.put(s.getName(), s);
		}

		// Build operation prerequisites: op -> list of ops that must run before op
		final Map<SqlOperation, Set<SqlOperation>> prerequisites = new IdentityHashMap<>();
		for (final SqlOperation op : operations) {
			prerequisites.put(op, new LinkedHashSet<>());
		}

		// 1. DROP dependencies and surviving-reference checks
		if (!dropOpsByTarget.isEmpty()) {
			for (final Schema origSchema : originalSchemas) {
				for (final AbstractSchemaObject<?> owner : ownersInSchema(origSchema)) {
					for (final AbstractColumn<?> col : columnsOf(owner)) {
						final NamedTypeReferenceResolution res = col.inspectNamedTypeReference();
						if (res.status() != NamedTypeReferenceStatus.RESOLVED) {
							continue;
						}
						final AbstractSchemaObject<?> droppedTarget = res.target();
						final List<SqlOperation> targetDrops = dropOpsByTarget.get(droppedTarget);
						if (targetDrops == null) {
							continue;
						}
						// Check if this reference still survives in target
						if (referenceSurvivesInTarget(owner, col, droppedTarget, targetSchemaMap)) {
							throw new IllegalArgumentException("Cannot DROP " + qualifiedLabel(droppedTarget)
									+ ": surviving reference from " + qualifiedLabel(owner) + "." + col.getName());
						}
						// Find releasing operations for this specific reference:
						// owner DROP, this column/attribute's DROP/type-changing ALTER, or full Type replacement
						final List<SqlOperation> releasingOps = findReleasingOperations(owner, col, droppedTarget,
								ownerDropOps, columnAlterOps, typeReplaceOps);
						if (releasingOps.isEmpty()) {
							throw new IllegalArgumentException("Cannot DROP " + qualifiedLabel(droppedTarget)
									+ ": no executable operation releases the reference from "
									+ qualifiedLabel(owner) + "." + col.getName());
						}
						for (final SqlOperation dropOp : targetDrops) {
							for (final SqlOperation relOp : releasingOps) {
								if (relOp != dropOp) {
									prerequisites.get(dropOp).add(relOp);
								}
							}
						}
					}
				}
			}
		}

		// 2. CREATE dependencies (target CREATE before consumer CREATE/ALTER)
		if (!createOpsByTarget.isEmpty()) {
			for (final Schema tgtSchema : targetSchemas) {
				for (final AbstractSchemaObject<?> owner : ownersInSchema(tgtSchema)) {
					final List<SqlOperation> consumerOps = opsByTargetOwner.get(owner);
					if (consumerOps == null) {
						continue;
					}
					for (final AbstractColumn<?> col : columnsOf(owner)) {
						final NamedTypeReferenceResolution res = col.inspectNamedTypeReference();
						if (res.status() != NamedTypeReferenceStatus.RESOLVED) {
							continue;
						}
						final List<SqlOperation> targetCreates = createOpsByTarget.get(res.target());
						if (targetCreates == null) {
							continue;
						}
						for (final SqlOperation consumerOp : consumerOps) {
							for (final SqlOperation createOp : targetCreates) {
								if (consumerOp != createOp) {
									prerequisites.get(consumerOp).add(createOp);
								}
							}
						}
					}
				}
			}
		}

		final boolean hasAnyEdge = prerequisites.values().stream().anyMatch(s -> !s.isEmpty());
		if (!hasAnyEdge) {
			return operations;
		}
		return stableTopologicalSortOperations(operations, prerequisites);
	}

	private static List<SqlOperation> findReleasingOperations(final AbstractSchemaObject<?> owner,
			final AbstractColumn<?> origCol, final AbstractSchemaObject<?> droppedTarget,
			final Map<AbstractSchemaObject<?>, List<SqlOperation>> ownerDropOps,
			final Map<AbstractColumn<?>, List<SqlOperation>> columnAlterOps,
			final Map<Type, List<SqlOperation>> typeReplaceOps) {
		final List<SqlOperation> result = new ArrayList<>();
		final List<SqlOperation> ownerDrops = ownerDropOps.get(owner);
		if (ownerDrops != null) {
			result.addAll(ownerDrops);
		}
		final List<SqlOperation> colAlters = columnAlterOps.get(origCol);
		if (colAlters != null) {
			for (final SqlOperation op : colAlters) {
				final Object tgt = op.getTarget();
				if (tgt == null) {
					// Column or TypeColumn DROP
					result.add(op);
				} else if (tgt instanceof AbstractColumn<?> tgtCol && !referencesTarget(tgtCol, droppedTarget)) {
					// Column or TypeColumn ALTER that removes/changes the reference
					result.add(op);
				}
			}
		}
		if (owner instanceof Type origType) {
			final List<SqlOperation> tReplaces = typeReplaceOps.get(origType);
			if (tReplaces != null) {
				for (final SqlOperation op : tReplaces) {
					if (op.getTarget() instanceof Type tgtType && !typeReferencesTarget(tgtType, droppedTarget)) {
						result.add(op);
					}
				}
			}
		}
		return result;
	}

	private static boolean typeReferencesTarget(final Type type, final AbstractSchemaObject<?> target) {
		for (final TypeColumn col : type.getColumns()) {
			if (referencesTarget(col, target)) {
				return true;
			}
		}
		return false;
	}

	private static boolean referencesTarget(final AbstractColumn<?> col, final AbstractSchemaObject<?> target) {
		final NamedTypeReferenceResolution res = col.inspectNamedTypeReference();
		if (!res.isValidBinding()) {
			return false;
		}
		final NamedTypeReferenceKind targetKind = target instanceof Type ? NamedTypeReferenceKind.TYPE
				: NamedTypeReferenceKind.DOMAIN;
		if (res.identity().kind() != targetKind) {
			return false;
		}
		return java.util.Objects.equals(target.getSchemaName(), res.identity().effectiveSchemaName())
				&& java.util.Objects.equals(target.getName(), res.identity().name());
	}

	private static boolean referenceSurvivesInTarget(final AbstractSchemaObject<?> origOwner,
			final AbstractColumn<?> origCol, final AbstractSchemaObject<?> droppedTarget,
			final Map<String, Schema> targetSchemaMap) {
		final Schema origSchema = origOwner.getAncestor(Schema.class);
		final Schema tgtSchema = origSchema == null ? null : targetSchemaMap.get(origSchema.getName());
		if (tgtSchema == null) {
			return false;
		}
		final AbstractSchemaObject<?> tgtOwner;
		if (origOwner instanceof Table) {
			tgtOwner = tgtSchema.getTables().get(origOwner.getName());
		} else if (origOwner instanceof Type) {
			tgtOwner = tgtSchema.getTypes().get(origOwner.getName());
		} else {
			return false;
		}
		if (tgtOwner == null) {
			return false;
		}
		final AbstractColumn<?> tgtCol = findColumn(tgtOwner, origCol.getName());
		if (tgtCol == null) {
			return false;
		}
		return referencesTarget(tgtCol, droppedTarget);
	}

	private static AbstractColumn<?> findColumn(final AbstractSchemaObject<?> owner, final String name) {
		if (owner instanceof Table t) {
			return t.getColumns().get(name);
		}
		if (owner instanceof Type t) {
			return t.getColumns().get(name);
		}
		return null;
	}

	private static AbstractSchemaObject<?> ownerObject(final AbstractColumn<?> col) {
		if (col instanceof Column c) {
			return c.getTable();
		}
		if (col instanceof TypeColumn tc) {
			return tc.getType();
		}
		return null;
	}

	private static List<AbstractSchemaObject<?>> ownersInSchema(final Schema schema) {
		final List<AbstractSchemaObject<?>> result = new ArrayList<>();
		result.addAll(schema.getTypes());
		result.addAll(schema.getTables());
		return result;
	}

	private static List<? extends AbstractColumn<?>> columnsOf(final AbstractSchemaObject<?> owner) {
		if (owner instanceof Table t) {
			return t.getColumns();
		}
		if (owner instanceof Type t) {
			return t.getColumns();
		}
		return List.of();
	}

	private static List<AbstractSchemaObject<?>> referencedTargetsInSet(final AbstractSchemaObject<?> obj,
			final Set<AbstractSchemaObject<?>> inSet) {
		final List<AbstractSchemaObject<?>> targets = new ArrayList<>();
		final Set<AbstractSchemaObject<?>> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		for (final AbstractColumn<?> col : columnsOf(obj)) {
			final NamedTypeReferenceResolution res = col.inspectNamedTypeReference();
			if (res.status() == NamedTypeReferenceStatus.RESOLVED) {
				final AbstractSchemaObject<?> target = res.target();
				if (inSet.contains(target) && seen.add(target)) {
					targets.add(target);
				}
			}
		}
		return targets;
	}

	private static List<AbstractSchemaObject<?>> stableTopologicalSort(
			final List<? extends AbstractSchemaObject<?>> objects,
			final Map<AbstractSchemaObject<?>, List<AbstractSchemaObject<?>>> deps) {
		final List<AbstractSchemaObject<?>> result = new ArrayList<>(objects.size());
		final Map<AbstractSchemaObject<?>, Integer> state = new IdentityHashMap<>();
		final Deque<AbstractSchemaObject<?>> stack = new ArrayDeque<>();
		for (final AbstractSchemaObject<?> obj : objects) {
			dfsVisit(obj, deps, state, stack, result);
		}
		return result;
	}

	private static void dfsVisit(final AbstractSchemaObject<?> node,
			final Map<AbstractSchemaObject<?>, List<AbstractSchemaObject<?>>> deps,
			final Map<AbstractSchemaObject<?>, Integer> state, final Deque<AbstractSchemaObject<?>> stack,
			final List<AbstractSchemaObject<?>> result) {
		final Integer st = state.get(node);
		if (st != null) {
			if (st == 1) {
				throw new IllegalArgumentException("Cyclic named-type dependency: " + formatCycle(stack, node));
			}
			return;
		}
		state.put(node, 1);
		stack.addLast(node);
		for (final AbstractSchemaObject<?> dep : deps.getOrDefault(node, List.of())) {
			dfsVisit(dep, deps, state, stack, result);
		}
		stack.removeLast();
		state.put(node, 2);
		result.add(node);
	}

	private static String formatCycle(final Deque<AbstractSchemaObject<?>> stack,
			final AbstractSchemaObject<?> repeated) {
		final List<String> path = new ArrayList<>();
		boolean started = false;
		for (final AbstractSchemaObject<?> item : stack) {
			if (item == repeated) {
				started = true;
			}
			if (started) {
				path.add(qualifiedLabel(item));
			}
		}
		path.add(qualifiedLabel(repeated));
		return String.join(" -> ", path);
	}

	private static List<SqlOperation> stableTopologicalSortOperations(final List<SqlOperation> operations,
			final Map<SqlOperation, Set<SqlOperation>> prerequisites) {
		final List<SqlOperation> result = new ArrayList<>(operations.size());
		final Map<SqlOperation, Integer> state = new IdentityHashMap<>();
		final Deque<SqlOperation> stack = new ArrayDeque<>();
		for (final SqlOperation op : operations) {
			dfsVisitOp(op, prerequisites, state, stack, result);
		}
		return result;
	}

	private static void dfsVisitOp(final SqlOperation node, final Map<SqlOperation, Set<SqlOperation>> prerequisites,
			final Map<SqlOperation, Integer> state, final Deque<SqlOperation> stack, final List<SqlOperation> result) {
		final Integer st = state.get(node);
		if (st != null) {
			if (st == 1) {
				throw new IllegalArgumentException(
						"Cyclic named-type DDL operation dependency: " + formatOpCycle(stack, node));
			}
			return;
		}
		state.put(node, 1);
		stack.addLast(node);
		for (final SqlOperation dep : prerequisites.getOrDefault(node, Set.of())) {
			dfsVisitOp(dep, prerequisites, state, stack, result);
		}
		stack.removeLast();
		state.put(node, 2);
		result.add(node);
	}

	private static String formatOpCycle(final Deque<SqlOperation> stack, final SqlOperation repeated) {
		final List<String> path = new ArrayList<>();
		boolean started = false;
		for (final SqlOperation item : stack) {
			if (item == repeated) {
				started = true;
			}
			if (started) {
				path.add(opLabel(item));
			}
		}
		path.add(opLabel(repeated));
		return String.join(" -> ", path);
	}

	private static String opLabel(final SqlOperation op) {
		final Object obj = op.getTarget() != null ? op.getTarget() : op.getOriginal();
		if (obj instanceof AbstractSchemaObject<?> schemaObj) {
			return op.getSqlType() + " " + qualifiedLabel(schemaObj);
		}
		return op.getSqlType() + " " + op.getSqlText();
	}

	private static String qualifiedLabel(final AbstractSchemaObject<?> obj) {
		final String schema = obj.getSchemaName();
		final String name = obj.getName() == null ? "<unnamed>" : obj.getName();
		return schema == null ? name : schema + "." + name;
	}
}
