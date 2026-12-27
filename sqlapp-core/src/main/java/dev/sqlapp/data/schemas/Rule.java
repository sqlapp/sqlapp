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

import static dev.sqlapp.util.CommonUtils.cast;

import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.TableNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;
import dev.sqlapp.util.xml.AbstractSetValue;
import dev.sqlapp.util.xml.StaxElementHandler;

/**
 * DB Rule(Postgres専用?)
 * 
 * @author satoh
 * 
 */
public final class Rule extends AbstractSchemaObject<Rule>
		implements HasParent<RuleCollection>, TableNameProperty<Rule> {
	/**
	 * ルールを設定するテーブル、ビュー名
	 */
	private Table table = null;

	/**
	 * コンストラクタ
	 */
	public Rule() {
	}

	/**
	 * コンストラクタ
	 * 
	 * @param name
	 */
	public Rule(String name) {
		super(name);
	}

	/**
	 * A rule name is unique only within its table, so collections and differences
	 * identify a rule by both.
	 */
	@Override
	protected String getSpecificName() {
		return this.table == null ? this.getName() : this.table.getName() + "." + this.getName();
	}

	@Override
	public boolean like(Object obj) {
		return super.like(obj) && CommonUtils.eq(this.getTableName(), ((Rule) obj).getTableName());
	}

	/** The specific name is derived and not written. */
	@Override
	protected void writeName(StaxWriter stax) throws XMLStreamException {
		stax.writeAttribute(SchemaProperties.NAME.getLabel(), this.getName());
		stax.writeAttribute(SchemaProperties.DISPLAY_NAME.getLabel(), this.getDisplayName());
	}

	@Override
	protected Supplier<Rule> newInstance() {
		return () -> new Rule();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.AbstractNamedDdlObject#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof Rule)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		Rule val = cast(obj);
		if (!equals(SchemaProperties.TABLE_NAME, val, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	@Override
	protected void toStringDetail(ToStringBuilder builder) {
		builder.add(SchemaProperties.TABLE_NAME, this.getTableName());
	}

	public Table getTable() {
		if (this.getParent() != null) {
			return this.table;
		}
		this.table = getTableFromParent(table);
		return table;
	}

	/**
	 * @return the tableName
	 */
	@Override
	public String getTableName() {
		if (this.table == null) {
			return null;
		}
		return getTable().getName();
	}

	/**
	 * @param tableName the tableName to set
	 */
	@Override
	public Rule setTableName(String tableName) {
		if (tableName == null) {
			this.table = null;
			nameChanged();
			return this;
		}
		Table table = new Table(tableName);
		table.setSchemaName(this.getSchemaName());
		this.table = getTableFromParent(table);
		nameChanged();
		return this;
	}

	/**
	 * @param table the table to set
	 */
	public Rule setTable(Table table) {
		if (table != null) {
			table.setSchemaName(this.getSchemaName());
		}
		this.table = getTableFromParent(table);
		nameChanged();
		return this;
	}

	protected Table getTableFromParent(Table table) {
		if (table == null) {
			return table;
		}
		if (this.getParent() == null) {
			return table;
		}
		Schema schema = this.getParent().getSchema();
		if (schema == null) {
			return table;
		}
		Table found = schema.getTables().get(table.getName());
		if (found == null) {
			found = schema.getViews().get(table.getName());
		}
		if (found == null) {
			found = schema.getMaterializedViews().get(table.getName());
		}
		// A relation that is not in the schema keeps its name.
		return found == null ? table : found;
	}

	@Override
	public Rule setSchemaName(String schemaName) {
		super.setSchemaName(schemaName);
		if (this.table != null) {
			this.table.setSchemaName(schemaName);
		}
		return this;
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		stax.writeAttribute(SchemaProperties.TABLE_NAME.getLabel(), this.getTableName());
		super.writeXmlOptionalAttributes(stax);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.AbstractSchemaObject#getParent()
	 */
	@Override
	public RuleCollection getParent() {
		return (RuleCollection) super.getParent();
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<Rule> getDbObjectXmlReaderHandler() {
		return new AbstractNamedObjectXmlReaderHandler<Rule>(this.newInstance()) {
			/**
			 * The table is not known yet, so a rule of the same name is not reused here;
			 * adding the rule to its collection compares both.
			 */
			@Override
			protected Rule getInstance(Object parentObject, String name, String specificName, String schemaName,
					Rule obj) {
				return obj;
			}

			@Override
			protected void initializeSetValue() {
				super.initializeSetValue();
				StaxElementHandler handler = new TableXmlReaderHandler();
				register(handler.getLocalName(), new AbstractSetValue<Rule, Object>() {
					@Override
					public void setValue(Rule target, String name, Object value) throws XMLStreamException {
						if (value instanceof String) {
							target.setTableName((String) value);
						} else if (value instanceof Table) {
							target.setTable((Table) value);
						}
					}
				});
				registerChild(handler);
			}
		};
	}

}
