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

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.SchemaModelProperty;
import dev.sqlapp.util.xml.AbstractSetValue;
import dev.sqlapp.util.xml.StaxElementHandler;

abstract class AbstractBaseDbObjectXmlReaderHandler<T extends AbstractBaseDbObject<?>>
		extends AbstractObjectXmlReaderHandler<T> {

	protected AbstractBaseDbObjectXmlReaderHandler(Supplier<T> supplier) {
		super(supplier);
	}

	private boolean setParent = true;

	@SuppressWarnings({ "rawtypes", "unchecked" })
	@Override
	protected void initializeSetValue() {
		super.initializeSetValue();
		Object obj = this.createNewInstance();
		if (obj instanceof Constraint || obj instanceof DomainCheckConstraint) {
			AbstractSetValue<T, Object> removedEnabled = new AbstractSetValue<T, Object>() {
				@Override
				public void setValue(T target, String name, Object value) {
					throw new IllegalArgumentException("Constraint XML attribute '" + name
							+ "' was removed; use enforced=\"true|false\" instead.");
				}
			};
			register("enabled", removedEnabled);
			register("enable", removedEnabled);
		}
		Set<SchemaModelProperty> properties = SchemaUtils.getAllSchemaProperties(obj.getClass());
		for (SchemaModelProperty prop : properties) {
			if (!isAutoRegistProp(prop)) {
				continue;
			}
			final String oldAttribute = RenamedSchemaXmlNames.oldAttribute(prop);
			if (oldAttribute != null) {
				register(oldAttribute, RenamedSchemaXmlNames.<T>rejectAttribute(oldAttribute, prop.getLabel()));
			}
			final String acceptedAttribute = RenamedSchemaXmlNames.acceptedAttribute(prop);
			if (acceptedAttribute != null) {
				register(acceptedAttribute, RenamedSchemaXmlNames.<T>acceptAttribute(prop));
			}
			final String oldElement = RenamedSchemaXmlNames.oldElement(prop);
			if (oldElement != null) {
				registerChild(RenamedSchemaXmlNames.rejectElement(oldElement, prop.getLabel()));
			}
			if (isDbObject(prop.getValueClass())) {
				List<StaxElementHandler> handlers = prop.getXmlHandlers();
				handlers.forEach(h -> {
					registerChild(h);
				});
				handlers.stream().filter(h -> h instanceof AbstractBaseDbObjectCollectionXmlReaderHandler)
						.map(h -> (AbstractBaseDbObjectCollectionXmlReaderHandler) h).forEach(h -> {
							h.setInstanceGetter((o) -> prop.getValue(o));
						});
				register(prop.getLabel(), new AbstractSetValue<T, Object>() {
					@Override
					public void setValue(T target, String name, Object setValue) throws XMLStreamException {
						prop.setValue(target, setValue);
					}
				});
			} else if (isCredential(prop)) {
				registerCredentialTextHandler(prop);
			} else {
				registerTextHandler(prop);
				List<StaxElementHandler> handlers = prop.getXmlHandlers();
				if (!handlers.isEmpty()) {
					registerTransparent(prop.getLabel(), handlers.toArray(new StaxElementHandler[0]));
				}
			}
		}
	}

	protected boolean isAutoRegistProp(SchemaModelProperty prop) {
		return true;
	}

	private static boolean isCredential(SchemaModelProperty prop) {
		return prop == SchemaProperties.PASSWORD || prop == SchemaProperties.PASSWORD_ENCRYPTED;
	}

	/**
	 * Loads a credential only when {@link XmlReaderOptions#isIncludeCredentials()}
	 * allows it, and otherwise rejects the file without echoing the value.
	 */
	private void registerCredentialTextHandler(SchemaModelProperty prop) {
		registerTextHandler(prop.getLabel(), new AbstractSetValue<T, Object>() {
			@Override
			public void setValue(T target, String name, Object value) throws XMLStreamException {
				if (!getReaderOptions().isIncludeCredentials()) {
					throw new XMLStreamException("Schema XML " + getLocalName() + " has the credential attribute '"
							+ prop.getLabel()
							+ "'. Remove it from the file, or set XmlReaderOptions.includeCredentials to load it.");
				}
				prop.setValue(target, value);
			}
		});
	}

	protected DbCommonObject<?> toParent(Object parentObject) {
		if (parentObject instanceof DbCommonObject<?>) {
			return ((DbCommonObject<?>) parentObject);
		}
		return null;
	}

	@Override
	protected T createNewInstance(Object parentObject) {
		T result = createNewInstance();
		DbCommonObject<?> parent = toParent(parentObject);
		if (parent != null) {
			setParent(result, parent);
		}
		return result;
	}

	protected void setParent(T t, DbCommonObject<?> parent) {
		if (this.setParent) {
			t.setParent(parent);
		}
	}

	protected AbstractBaseDbObjectXmlReaderHandler<T> setSetParent(boolean setParent) {
		this.setParent = setParent;
		return this;
	}

	private final String LOCAL_NAME = createNewInstance().getSimpleName();

	@Override
	public String getLocalName() {
		return LOCAL_NAME;
	}
}
