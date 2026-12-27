/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.schemas;

import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.object.ReferenceColumnsProperty;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;

/**
 * Named NOT NULL constraint on one table column.
 */
public final class NotNullConstraint extends Constraint implements ReferenceColumnsProperty<NotNullConstraint>, dev.sqlapp.data.schemas.properties.NoInheritProperty<NotNullConstraint> {
	private final ReferenceColumnCollection columns = new ReferenceColumnCollection();
	private boolean noInherit;

	public NotNullConstraint() {
	}

	public NotNullConstraint(String name) {
		super(name);
	}

	public NotNullConstraint(String name, Column column) {
		super(name);
		setColumn(column);
	}

	@Override
	protected Supplier<Constraint> newInstance() {
		return NotNullConstraint::new;
	}

	@Override
	public ReferenceColumnCollection getColumns() {
		return columns;
	}

	public Column getColumn() {
		return columns.isEmpty() ? null : columns.get(0).getColumn();
	}

	public String getColumnName() {
		return columns.isEmpty() ? null : columns.get(0).getName();
	}

	public Table getTable() {
		return getParent() == null ? null : getParent().getTable();
	}

	public NotNullConstraint setColumn(Column column) {
		columns.clear();
		if (column != null) {
			columns.add(new ReferenceColumn(column));
			if (!Boolean.FALSE.equals(getEnforced()))
				column.setNotNull(true);
		}
		return this;
	}

	public NotNullConstraint setColumnName(String columnName) {
		columns.clear();
		if (columnName != null) {
			columns.add(columnName);
		}
		return this;
	}

	public boolean isNoInherit() {
		return noInherit;
	}

	public NotNullConstraint setNoInherit(boolean noInherit) {
		this.noInherit = noInherit;
		return this;
	}

	@Override
	public NotNullConstraint setValidated(Boolean value) {
		super.setValidated(value);
		return this;
	}
	@Override
	public NotNullConstraint setEnforced(Boolean value) {
		super.setEnforced(value);
		return this;
	}

	void resetColumn(Table table) {
		columns.setTable(table);
		if (!Boolean.FALSE.equals(getEnforced()) && getColumn() != null) {
			getColumn().setNotNull(true);
		}
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		if (noInherit) {
			stax.writeAttribute(SchemaProperties.NO_INHERIT, this);
		}
	}

	@Override
	protected void writeXmlOptionalValues(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalValues(stax);
		columns.writeXml(stax);
	}

	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof NotNullConstraint)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		NotNullConstraint val = (NotNullConstraint) obj;
		return equals(SchemaProperties.NO_INHERIT, val, equalsHandler) && eqColumnName(columns, val.columns)
				&& equalsHandler.equalsResult(this, obj);
	}

	private boolean eqColumnName(ReferenceColumnCollection left, ReferenceColumnCollection right) {
		return left.size() == right.size()
				&& (left.isEmpty() || java.util.Objects.equals(left.get(0).getName(), right.get(0).getName()));
	}

	@Override
	protected void cloneProperties(Constraint clone) {
		super.cloneProperties(clone);
		NotNullConstraint copy = (NotNullConstraint) clone;
		copy.noInherit = noInherit;
		if (!columns.isEmpty()) {
			copy.columns.add(columns.get(0).clone());
		}
	}

	@Override
	protected void toStringDetail(ToStringBuilder builder) {
		builder.add("columnName", getColumnName());
		builder.add(SchemaProperties.NO_INHERIT, noInherit);
		super.toStringDetail(builder);
	}

	@Override
	protected NotNullConstraint instance() {
		return this;
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<Constraint> getDbObjectXmlReaderHandler() {
		return new AbstractNamedObjectXmlReaderHandler<Constraint>(NotNullConstraint::new) {
			@Override
			protected ConstraintCollection toParent(Object parentObject) {
				return parentObject instanceof ConstraintCollection ? (ConstraintCollection) parentObject : null;
			}
		};
	}
}
