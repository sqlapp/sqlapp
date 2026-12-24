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

import dev.sqlapp.data.schemas.properties.ColumnNameProperty;
import dev.sqlapp.data.schemas.properties.EnabledProperty;
import dev.sqlapp.data.schemas.properties.SchemaNameProperty;
import dev.sqlapp.data.schemas.properties.TableNameProperty;
import dev.sqlapp.data.schemas.properties.TableSchemaNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;

/**
 * Mask
 * 
 * @author satoh
 * 
 */
public final class Mask extends AbstractSchemaObject<Mask>
		implements HasParent<MaskCollection>, SchemaNameProperty<Mask>, TableSchemaNameProperty<Mask>,
		TableNameProperty<Mask>, ColumnNameProperty<Mask>, EnabledProperty<Mask> {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -233129040207248096L;

	private Column column = null;

	private boolean enable = true;

	/**
	 * コンストラクタ
	 */
	public Mask() {
	}

	/**
	 * コンストラクタ
	 * 
	 * @param name
	 */
	public Mask(String name) {
		super(name);
	}

	@Override
	protected Supplier<Mask> newInstance() {
		return () -> new Mask();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.AbstractNamedDdlObject#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof Mask)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		Mask mask = (Mask) obj;
		if (!equals(SchemaProperties.TABLE_SCHEMA_NAME, mask, equalsHandler))
			return false;
		if (!equals(SchemaProperties.TABLE_NAME, mask, equalsHandler))
			return false;
		if (!equals(SchemaProperties.COLUMN_NAME, mask, equalsHandler))
			return false;
		if (!equals(SchemaProperties.ENABLED, mask, equalsHandler))
			return false;
		return equalsHandler.equalsResult(this, obj);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.AbstractSchemaObject#getParent()
	 */
	@Override
	public MaskCollection getParent() {
		return (MaskCollection) super.getParent();
	}

	/**
	 * @return the column
	 */
	public Column getColumn() {
		if (column == null) {
			return null;
		}
		if (column.getParent() == null) {
			Table table = SchemaUtils.getTableFromParent(
					column.getSchemaName() != null ? column.getSchemaName() : this.getSchemaName(),
					column.getTableName(), this);
			if (table != null) {
				Column col = table.getColumns().get(this.column.getName());
				if (col != null) {
					this.column = col;
				}
			}
		}
		return column;
	}

	@Override
	protected void toStringDetail(ToStringBuilder builder) {
		builder.add(SchemaProperties.TABLE_SCHEMA_NAME, getTableSchemaName());
		builder.add(SchemaProperties.TABLE_NAME, getTableName());
		builder.add(SchemaProperties.COLUMN_NAME, getColumnName());
		builder.add(SchemaProperties.ENABLED, isEnabled());
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		stax.writeAttribute(SchemaProperties.TABLE_SCHEMA_NAME.getLabel(), getTableSchemaName());
		stax.writeAttribute(SchemaProperties.TABLE_NAME.getLabel(), getTableName());
		stax.writeAttribute(SchemaProperties.COLUMN_NAME.getLabel(), getColumnName());
		if (!isEnabled())
			stax.writeAttribute(SchemaProperties.ENABLED.getLabel(), false);
	}

	@Override
	public String getColumnName() {
		if (this.getColumn() != null) {
			return this.getColumn().getName();
		}
		return null;
	}

	@Override
	public Mask setColumnName(String columnName) {
		if (this.column == null)
			this.column = new Column();
		else if (!CommonUtils.eq(this.column.getName(), columnName))
			this.column = copyColumnReference();
		this.column.setName(columnName);
		return instance();
	}

	@Override
	public String getTableName() {
		if (this.getColumn() != null) {
			return this.getColumn().getTableName();
		}
		return null;
	}

	public Table getTable() {
		if (this.getColumn() != null) {
			Table table = this.getColumn().getTable();
			if (table != null) {
				return table;
			}
			table = new Table(this.getColumn().getTableName());
			table.setSchemaName(this.getColumn().getSchemaName());
			return table;
		}
		return null;
	}

	@Override
	public Mask setTableName(String tableName) {
		if (this.column == null)
			this.column = new Column();
		else if (!CommonUtils.eq(this.column.getTableName(), tableName))
			this.column = copyColumnReference();
		this.column.setTableName(tableName);
		return instance();
	}

	@Override
	public String getTableSchemaName() {
		if (this.getColumn() != null) {
			return this.getColumn().getSchemaName();
		}
		return null;
	}

	@Override
	public Mask setTableSchemaName(String tableSchemaName) {
		if (this.column == null)
			this.column = new Column();
		else if (!CommonUtils.eq(this.column.getSchemaName(), tableSchemaName))
			this.column = copyColumnReference();
		this.column.setSchemaName(tableSchemaName);
		return instance();
	}

	private Column copyColumnReference() {
		Column reference = new Column(column.getName());
		reference.setSchemaName(column.getSchemaName());
		reference.setTableName(column.getTableName());
		return reference;
	}

	@Override
	public boolean isEnabled() {
		return this.enable;
	}

	@Override
	public Mask setEnabled(boolean value) {
		this.enable = value;
		return instance();
	}

	@Override
	protected void validate() {
		super.validate();
		this.getColumn();
	}

}
