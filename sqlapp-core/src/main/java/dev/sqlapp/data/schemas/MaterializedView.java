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
import dev.sqlapp.data.schemas.properties.OwnerNameProperty;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;

/**
 * マテリアライズドビュークラス
 * 
 * @author tatsuo satoh
 * 
 */
public class MaterializedView extends Table implements OwnerNameProperty<MaterializedView> {
	private String ownerName;

	@Override
	public String getOwnerName() {
		return ownerName;
	}

	@Override
	public MaterializedView setOwnerName(String ownerName) {
		this.ownerName = ownerName;
		return this;
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		stax.writeAttribute(SchemaProperties.OWNER_NAME.getLabel(), getOwnerName());
	}

	@Override
	protected void toString(ToStringBuilder builder) {
		super.toString(builder);
		builder.add(SchemaProperties.OWNER_NAME, getOwnerName());
	}

	/**
	 * デフォルトコンストラクタ
	 */
	public MaterializedView() {
	}

	/**
	 * コンストラクタ
	 */
	public MaterializedView(String name) {
		super(name);
	}

	@Override
	protected Supplier<Table> newInstance() {
		return () -> new MaterializedView();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.Table#equals(java.lang.Object,
	 * dev.sqlapp.data.schemas.EqualsHandler)
	 */
	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof MaterializedView)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		return equals(SchemaProperties.OWNER_NAME, (MaterializedView) obj, equalsHandler);
	}

	@Override
	protected TableXmlReaderHandler getDbObjectXmlReaderHandler() {
		return new TableXmlReaderHandler(this.newInstance()) {
			@Override
			public String getLocalName() {
				return "materializedView";
			}

			@Override
			protected TableCollection toParent(Object parentObject) {
				TableCollection parent = null;
				if (parentObject instanceof TableCollection) {
					parent = (TableCollection) parentObject;
				} else if (parentObject instanceof Schema) {
					Schema schema = (Schema) parentObject;
					parent = schema.getMaterializedViews();
				}
				return parent;
			}
		};
	}

	@Override
	public MaterializedViewCollection getParent() {
		return (MaterializedViewCollection) super.getParent();
	}
}
