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

import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.ExpressionProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;

/**
 * チェック制約クラス
 * 
 * @author satoh
 * 
 */
public class CheckConstraint extends Constraint implements ExpressionProperty<CheckConstraint>, dev.sqlapp.data.schemas.properties.NoInheritProperty<CheckConstraint> {
	/** 制約式 */
	private String expression = null;

	private Column column = null;
	private boolean noInherit;

	@Override
	public boolean isNoInherit() {
		return noInherit;
	}
	@Override
	public CheckConstraint setNoInherit(boolean value) {
		noInherit = value;
		return this;
	}

	/**
	 * コンストラクタ
	 */
	protected CheckConstraint() {
	}

	/**
	 * コンストラクタ
	 */
	protected CheckConstraint(Column column) {
		this.column = column;
	}

	protected void setColumn(Column column) {
		this.column = column;
	}

	@Override
	protected Supplier<Constraint> newInstance() {
		return () -> new CheckConstraint();
	}

	@Override
	public CheckConstraint clone() {
		return (CheckConstraint) super.clone();
	}

	/**
	 * コンストラクタ
	 * 
	 * @param constraintName 制約名
	 * @param expression     チェック制約式
	 */
	public CheckConstraint(final String constraintName, final String expression) {
		super(constraintName);
		this.expression = expression;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.Constraint#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof CheckConstraint)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		CheckConstraint val = (CheckConstraint) obj;
		if (!equals(SchemaProperties.NO_INHERIT, val, equalsHandler) || !equals(SchemaProperties.EXPRESSION, val, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	public Table getTable() {
		Table table = null;
		if (column != null) {
			table = column.getAncestor(Table.class);
		}
		if (table != null) {
			return table;
		}
		table = this.getAncestor(Table.class);
		if (table != null) {
			return table;
		}
		return null;
	}

	@Override
	protected void toStringDetail(ToStringBuilder builder) {
		super.toStringDetail(builder);
		builder.add(SchemaProperties.EXPRESSION, this.expression);
		builder.add(SchemaProperties.NO_INHERIT, noInherit);
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		stax.writeAttribute(SchemaProperties.EXPRESSION, this);
		if (noInherit) stax.writeAttribute(SchemaProperties.NO_INHERIT, this);
	}

	@Override
	public String getExpression() {
		return expression;
	}

	@Override
	public CheckConstraint setExpression(final String expression) {
		this.expression = expression;
		return this;
	}

	private static final EqualsHandler EQUALS_HANDLER = new IncludeFilterEqualsHandler(
			SchemaProperties.EXPRESSION.getLabel());

	@Override
	public boolean like(Object obj) {
		if (!(obj instanceof CheckConstraint)) {
			return false;
		}
		CheckConstraint con = (CheckConstraint) obj;
		if (!CommonUtils.eq(this.getName(), con.getName())) {
			if (this.getParent() != null && con.getParent() != null) {
				if (this.getParent().contains(con.getName()) || con.getParent().contains(this.getName())) {
					return false;
				}
			}
		}
		if (equals(obj, EQUALS_HANDLER)) {
			return true;
		}
		return false;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.DbCommonObject#toStringSimple()
	 */
	@Override
	public String toStringSimple() {
		ToStringBuilder builder = new ToStringBuilder(this.getSimpleName());
		if (this.getParent() == null) {
			builder.add(SchemaProperties.CATALOG_NAME, this.getCatalogName());
			builder.add(SchemaProperties.SCHEMA_NAME, this.getSchemaName());
		}
		builder.add(SchemaProperties.NAME, this.getName());
		builder.add(SchemaProperties.EXPRESSION, this.getExpression());
		return builder.toString();
	}

	@Override
	protected CheckConstraint instance() {
		return this;
	}

	@Override
	public CheckConstraint setValidated(Boolean value) {
		super.setValidated(value);
		return this;
	}

	@Override
	public CheckConstraint setEnforced(Boolean bool) {
		super.setEnforced(bool);
		return instance();
	}

	@Override
	public CheckConstraint setDeferrability(Deferrability deferrability) {
		super.setDeferrability(deferrability);
		return this;
	}

	@Override
	public CheckConstraint setDeferrability(String deferrability) {
		super.setDeferrability(deferrability);
		return this;
	}
}
