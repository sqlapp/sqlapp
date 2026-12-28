/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import javax.xml.stream.Location;
import javax.xml.stream.XMLStreamException;

import dev.sqlapp.util.StaxReader;

/**
 * Version of the Schema XML format, written as the {@code formatVersion}
 * attribute of the root element.
 * <p>
 * Writers always write {@link #CURRENT_VERSION}. Readers accept a document
 * without the attribute as the current version, so that documents written
 * before the attribute existed still load, and reject any other version with an
 * error instead of reading it with the wrong meaning. Increase the version when
 * a change to the format would make an older reader misread a document.
 * </p>
 */
public final class SchemaXmlFormat {

	/** Name of the root element attribute that holds the format version. */
	public static final String VERSION_ATTRIBUTE = "formatVersion";

	/** Format version written by this release and the only one it reads. */
	public static final int CURRENT_VERSION = 1;

	private SchemaXmlFormat() {
	}

	/**
	 * Checks the format version of the root element the reader is positioned on.
	 *
	 * @param reader reader positioned on the root start element
	 * @throws XMLStreamException when the version is not supported
	 */
	public static void checkVersion(final StaxReader reader) throws XMLStreamException {
		final int size = reader.getAttributeCount();
		for (int i = 0; i < size; i++) {
			if (VERSION_ATTRIBUTE.equals(reader.getAttributeLocalName(i))) {
				checkVersion(reader.getAttributeValue(i), reader.getLocation());
				return;
			}
		}
	}

	static void checkVersion(final String value, final Location location) throws XMLStreamException {
		if (String.valueOf(CURRENT_VERSION).equals(value == null ? null : value.trim())) {
			return;
		}
		throw new XMLStreamException(
				"Unsupported Schema XML " + VERSION_ATTRIBUTE + " \"" + value + "\"; this sqlapp reads version "
						+ CURRENT_VERSION + ". Use the sqlapp release that wrote the file, or export the schema again.",
				location);
	}
}
