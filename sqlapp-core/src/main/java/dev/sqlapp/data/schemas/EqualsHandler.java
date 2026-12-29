/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.schemas;

import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

/**
 * equalsの判定を行うためのインタフェース
 * 
 * @author satoh
 * 
 */
public class EqualsHandler implements Cloneable {

	/**
	 * The handler behind {@code equals(Object)} of the model. Package-private so
	 * that no caller can change it: create a new handler to configure a comparison.
	 */
	static final EqualsHandler DEFAULT = new EqualsHandler();

	private BiPredicate<Object, Object> referenceEqualsPredicate = (object1, object2) -> {
		if (object1 == object2) {
			return true;
		}
		if (object2 == null) {
			return false;
		}
		return false;
	};

	private EqualsPredicate valueEqualsPredicate = (propertyName, eq, object1, object2, value1, value2) -> {
		return eq;
	};

	private BiPredicate<Object, Object> equalsLastPredicate = (object1, object2) -> {
		return true;
	};

	private RenameDetection renameDetection = RenameDetection.NONE;

	/**
	 * @return whether the diff infers column renames;
	 *         {@link RenameDetection#NONE} by default
	 */
	public RenameDetection getRenameDetection() {
		return renameDetection;
	}

	/**
	 * Sets whether the diff infers column renames.
	 *
	 * @param renameDetection NONE, INFER or EXPLICIT
	 * @return this
	 */
	public EqualsHandler setRenameDetection(final RenameDetection renameDetection) {
		this.renameDetection = java.util.Objects.requireNonNull(renameDetection, "renameDetection");
		return this;
	}

	private ColumnRenameDeclarations columnRenameDeclarations = ColumnRenameDeclarations.EMPTY;

	/**
	 * @return the declared column renames used with
	 *         {@link RenameDetection#EXPLICIT}; empty by default
	 */
	public ColumnRenameDeclarations getColumnRenameDeclarations() {
		return columnRenameDeclarations;
	}

	/**
	 * Sets the declared column renames. Declarations need
	 * {@link RenameDetection#EXPLICIT}: the diff rejects them with any other
	 * mode, so that an intended rename never silently becomes a DROP and an ADD.
	 *
	 * @param columnRenameDeclarations the declarations
	 * @return this
	 */
	public EqualsHandler setColumnRenameDeclarations(final ColumnRenameDeclarations columnRenameDeclarations) {
		this.columnRenameDeclarations = java.util.Objects.requireNonNull(columnRenameDeclarations,
				"columnRenameDeclarations");
		return this;
	}

	private TableRenameDeclarations tableRenameDeclarations = TableRenameDeclarations.EMPTY;

	/**
	 * @return the declared table renames used with {@link RenameDetection#EXPLICIT};
	 *         empty by default
	 */
	public TableRenameDeclarations getTableRenameDeclarations() {
		return tableRenameDeclarations;
	}

	/**
	 * Sets the declared table renames. They need {@link RenameDetection#EXPLICIT},
	 * and {@link TableRenames#apply} has to apply them before the diff: a diff
	 * rejects a handler that still has them, so that a declared rename never silently
	 * becomes a DROP and a CREATE.
	 *
	 * @param tableRenameDeclarations the declarations
	 * @return this
	 */
	public EqualsHandler setTableRenameDeclarations(final TableRenameDeclarations tableRenameDeclarations) {
		this.tableRenameDeclarations = java.util.Objects.requireNonNull(tableRenameDeclarations,
				"tableRenameDeclarations");
		return this;
	}

	/** A diff matches tables by name, so it cannot apply table renames itself. */
	static void requireAppliedTableRenames(final EqualsHandler handler) {
		if (handler != null && !handler.tableRenameDeclarations.isEmpty()) {
			throw new RenameDeclarationException("Table rename declarations must be applied with TableRenames.apply "
					+ "before the diff: " + handler.tableRenameDeclarations);
		}
	}

	/**
	 * Checks that the rename mode and the declarations fit together.
	 *
	 * @throws RenameDeclarationException when declarations are set without
	 *                                          EXPLICIT
	 */
	public void validateRenameSettings() {
		if ((!columnRenameDeclarations.isEmpty() || !tableRenameDeclarations.isEmpty())
				&& renameDetection != RenameDetection.EXPLICIT) {
			throw new RenameDeclarationException("Rename declarations need renameDetection "
					+ "EXPLICIT, but it is " + renameDetection + "; set EXPLICIT or remove the declarations");
		}
	}

	/**
	 * @return the referenceEqualsPredicate
	 */
	public BiPredicate<Object, Object> getReferenceEqualsPredicate() {
		return referenceEqualsPredicate;
	}

	/**
	 * @param referenceEqualsPredicate the referenceEqualsPredicate to set
	 * @return this
	 */
	public EqualsHandler setReferenceEqualsPredicate(BiPredicate<Object, Object> referenceEqualsPredicate) {
		this.referenceEqualsPredicate = referenceEqualsPredicate;
		return this;
	}

	/**
	 * @return the valueEqualsPredicate
	 */
	public EqualsPredicate getValueEqualsPredicate() {
		return valueEqualsPredicate;
	}

	/**
	 * @param valueEqualsPredicate the valueEqualsPredicate to set
	 * @return this
	 */
	public EqualsHandler setValueEqualsPredicate(EqualsPredicate valueEqualsPredicate) {
		this.valueEqualsPredicate = valueEqualsPredicate;
		return this;
	}

	/**
	 * @return the equalsLastPredicate
	 */
	public BiPredicate<Object, Object> getEqualsLastPredicate() {
		return equalsLastPredicate;
	}

	/**
	 * @param equalsLastPredicate the equalsLastPredicate to set
	 * @return this
	 */
	public EqualsHandler setEqualsLastPredicate(BiPredicate<Object, Object> equalsLastPredicate) {
		this.equalsLastPredicate = equalsLastPredicate;
		return this;
	}

	@FunctionalInterface
	public static interface EqualsPredicate {
		boolean contextEquals(String propertyName, boolean eq, Object object1, Object object2, Object value1,
				Object value2);
	}

	/**
	 * 参照の比較結果を返します
	 * 
	 * @param object1 比較対象オブジェクト1
	 * @param object2 比較対象オブジェクト2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean referenceEquals(Object object1, Object object2) {
		return getReferenceEqualsPredicate().test(object1, object2);
	}

	/**
	 * プロパティの値の比較を実施します。
	 * 
	 * @param propertyName プロパティ名
	 * @param object1      比較対象オブジェクト1
	 * @param object2      比較対象オブジェクト2
	 * @param value1       比較対象値1
	 * @param value2       比較対象値2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean valueEquals(String propertyName, Object object1, Object object2, Object value1, Object value2,
			BooleanSupplier p) {
		if (value1 instanceof DbCommonObject) {
			if (((DbCommonObject<?>) value1).equals(value2, this)) {
				return true;
			} else {
				return false;
			}
		}
		return getValueEqualsPredicate().contextEquals(propertyName, p.getAsBoolean(), object1, object2, value1,
				value2);
	}

	/**
	 * Whether an element of a collection is left out of a difference entirely: no
	 * addition, deletion or change is reported for it, so no SQL is generated for
	 * it. The comparison of the owning objects is not changed.
	 *
	 * @param originals collection before, or {@code null}
	 * @param targets   collection after, or {@code null}
	 * @param original  element before, or {@code null} for an addition
	 * @param target    element after, or {@code null} for a deletion
	 * @return true to leave the element out. Defaults to false.
	 */
	protected boolean excludes(final DbObjectCollection<?> originals, final DbObjectCollection<?> targets,
			final Object original, final Object target) {
		return false;
	}

	/**
	 * 最終的な比較結果を返します
	 * 
	 * @param object1 比較対象オブジェクト1
	 * @param object2 比較対象オブジェクト2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean equalsResult(Object object1, Object object2) {
		return getEqualsLastPredicate().test(object1, object2);
	}

	@Override
	public EqualsHandler clone() {
		EqualsHandler clone;
		try {
			clone = (EqualsHandler) super.clone();
			return clone;
		} catch (CloneNotSupportedException e) {
			throw new RuntimeException(e);
		}
	}
}
