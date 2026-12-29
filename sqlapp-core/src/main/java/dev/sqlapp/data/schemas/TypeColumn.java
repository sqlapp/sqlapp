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

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.CheckProperty;
import dev.sqlapp.data.schemas.properties.TypeNameProperty;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;
import dev.sqlapp.util.xml.AbstractSetValue;

/**
 * ユーザー定義型(STRUCT)のカラム
 * 
 */
public final class TypeColumn extends AbstractColumn<TypeColumn>
		implements HasParent<TypeColumnCollection>, TypeNameProperty<TypeColumn>, CheckProperty<TypeColumn> {

	public TypeColumn() {
	}

	/**
	 * コンストラクタ
	 * 
	 * @param name
	 */
	public TypeColumn(String name) {
		super(name);
	}

	@Override
	protected Supplier<TypeColumn> newInstance() {
		return () -> new TypeColumn();
	}

	/**
	 * タイプ名
	 */
	private String typeName = null;
	/**
	 * 制約式
	 */
	private String check = null;
	private final DomainReferenceState domainReference = new DomainReferenceState();

	DomainReferenceState domainReferenceState() {
		return domainReference;
	}

	public Domain getDomain() {
		return domainReference.getDomain(this);
	}

	public TypeColumn setDomain(Domain domain) {
		domainReference.setDomain(domain);
		return this;
	}

	public String getDomainName() {
		return domainReference.getDomainName();
	}

	public TypeColumn setDomainName(String name) {
		domainReference.setDomainName(name);
		return this;
	}

	public String getDomainSchemaName() {
		return domainReference.getDomainSchemaName();
	}

	public TypeColumn setDomainSchemaName(String schema) {
		domainReference.setDomainSchemaName(schema);
		return this;
	}

	public String getDomainColumnName() {
		return domainReference.getDomainColumnName(this);
	}

	public TypeColumn setDomainColumnName(String name) {
		domainReference.setDomainColumnName(name);
		return this;
	}

	public DomainReferenceSemantics getDomainReferenceSemantics() {
		return domainReference.getDomainReferenceSemantics();
	}

	public TypeColumn setDomainReferenceSemantics(DomainReferenceSemantics semantics) {
		domainReference.setDomainReferenceSemantics(semantics);
		return this;
	}

	@Override
	protected void cloneProperties(final TypeColumn clone) {
		super.cloneProperties(clone);
		this.domainReference.copyTo(clone.domainReference);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.AbstractColumn#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof TypeColumn)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		TypeColumn val = (TypeColumn) obj;
		if (!NamedTypeReferences.domainBindingEquals(this, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.CHECK, val, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	@Override
	protected void toStringDetail(ToStringBuilder builder) {
		super.toStringDetail(builder);
		if (!isEmpty(this.getCheck())) {
			builder.add(SchemaProperties.CHECK, this.getCheck());
		}
	}

	public String getCheck() {
		return check;
	}

	public TypeColumn setCheck(String check) {
		this.check = check;
		return this;
	}

	@Override
	protected String getSimpleName() {
		return "column";
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		stax.writeAttribute(SchemaProperties.CHECK.getLabel(), this.getCheck());
		this.domainReference.writeXmlAttributes(this, stax);
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<TypeColumn> getDbObjectXmlReaderHandler() {
		return new AbstractNamedObjectXmlReaderHandler<TypeColumn>(this.newInstance()) {
			@Override
			protected void initializeSetValue() {
				super.initializeSetValue();
				register("domainName", new AbstractSetValue<TypeColumn, String>() {
					@Override
					public void setValue(TypeColumn target, String name, String value) {
						target.setDomainName(value);
					}
				});
				register("domainSchemaName", new AbstractSetValue<TypeColumn, String>() {
					@Override
					public void setValue(TypeColumn target, String name, String value) {
						target.setDomainSchemaName(value);
					}
				});
				register("domainColumnName", new AbstractSetValue<TypeColumn, String>() {
					@Override
					public void setValue(TypeColumn target, String name, String value) {
						target.setDomainColumnName(value);
					}
				});
				register("domainReferenceSemantics", new AbstractSetValue<TypeColumn, String>() {
					@Override
					public void setValue(TypeColumn target, String name, String value) {
						target.setDomainReferenceSemantics(
								isEmpty(value) ? null : DomainReferenceSemantics.valueOf(value));
					}
				});
			}

			@Override
			protected TypeColumnCollection toParent(final Object parentObject) {
				if (parentObject instanceof TypeColumnCollection) {
					return (TypeColumnCollection) parentObject;
				}
				return null;
			}
		};
	}

	@Override
	protected void writeXmlOptionalValues(StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalValues(stax);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.AbstractSchemaObject#getParent()
	 */
	@Override
	public TypeColumnCollection getParent() {
		return (TypeColumnCollection) super.getParent();
	}

	public Type getType() {
		TypeColumnCollection columns = getParent();
		if (columns == null) {
			return null;
		}
		return columns.getParent();
	}

	/**
	 * @return カタログ名を取得します
	 */
	@Override
	public String getCatalogName() {
		Type type = getType();
		if (type != null) {
			return null;
		}
		return super.getCatalogName();
	}

	/**
	 * @return スキーマ名を取得します
	 */
	@Override
	public String getSchemaName() {
		Type type = getType();
		if (type != null) {
			return null;
		}
		return super.getSchemaName();
	}

	@Override
	public String getTypeName() {
		Type type = getType();
		if (type != null) {
			return type.getName();
		}
		return typeName;
	}

	@Override
	public TypeColumn setTypeName(String typeName) {
		this.typeName = typeName;
		return this;
	}
}