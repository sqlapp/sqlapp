/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Map;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.SchemaPropertyDescriptor;
import dev.sqlapp.util.StaxReader;
import dev.sqlapp.util.xml.AbstractSetValue;
import dev.sqlapp.util.xml.AbstractStaxElementHandler;
import dev.sqlapp.util.xml.StaxElementHandler;

/**
 * Schema XML names renamed before 1.0. The reader ignores unknown names, so an
 * old name would silently load the default (enabled, no included columns) and a later diff would change the database. A file with an old name
 * fails instead, naming the new one.
 */
final class RenamedSchemaXmlNames {

	/**
	 * Old attribute names. Names match without case, so the old {@code readonly}
	 * still reads as {@code readOnly} and needs no entry.
	 */
	private static final Map<SchemaPropertyDescriptor, String> OLD_ATTRIBUTES = Map.of(SchemaProperties.ENABLED,
			"enable");

	private static final Map<SchemaPropertyDescriptor, String> OLD_ELEMENTS = Map.of(
			SchemaObjectProperties.INCLUDED_COLUMNS, "includes");

	private RenamedSchemaXmlNames() {
	}

	/**
	 * @param prop a property
	 * @return the old attribute name of the property, or null
	 */
	static String oldAttribute(final SchemaPropertyDescriptor prop) {
		return OLD_ATTRIBUTES.get(prop);
	}

	/**
	 * @param prop a property
	 * @return the old element name of the property, or null
	 */
	static String oldElement(final SchemaPropertyDescriptor prop) {
		return OLD_ELEMENTS.get(prop);
	}

	/**
	 * @param <T>     the object type
	 * @param oldName the old attribute name
	 * @param newName the new attribute name
	 * @return a setter that rejects the old attribute
	 */
	static <T> AbstractSetValue<T, Object> rejectAttribute(final String oldName, final String newName) {
		return new AbstractSetValue<T, Object>() {
			@Override
			public void setValue(final T target, final String name, final Object value) throws XMLStreamException {
				throw new XMLStreamException(message("attribute", oldName, newName));
			}
		};
	}

	/**
	 * @param oldName the old element name
	 * @param newName the new element name
	 * @return a handler that rejects the old element
	 */
	static StaxElementHandler rejectElement(final String oldName, final String newName) {
		return new AbstractStaxElementHandler() {
			@Override
			public String getLocalName() {
				return oldName;
			}

			@Override
			protected void doHandle(final StaxReader reader, final Object parentObject) throws XMLStreamException {
				throw new XMLStreamException(message("element", oldName, newName));
			}

			@Override
			protected void doCallback(final StaxReader reader, final StaxElementHandler child, final String name,
					final Object parentObject, final Object childValue) throws XMLStreamException {
			}
		};
	}

	private static String message(final String kind, final String oldName, final String newName) {
		return "The Schema XML " + kind + " '" + oldName + "' was renamed to '" + newName
				+ "'. Rename it in the file, or export the Schema XML again.";
	}
}
