/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.util.MessageDigests;

/**
 * A Schema XML file that was read without external entities.
 *
 * @param file        absolute path
 * @param root        the model
 * @param fingerprint hash of the file content that was read
 */
public record SchemaXmlInput(Path file, DbCommonObject<?> root, String fingerprint) {

	/**
	 * @param file Schema XML file
	 * @return the model and the hash of the same bytes
	 * @throws IOException              when the file cannot be read or is not XML
	 * @throws IllegalArgumentException when it is not a readable file or has a
	 *                                  DOCTYPE
	 */
	public static SchemaXmlInput read(final Path file) throws IOException {
		if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
			throw new IllegalArgumentException("Select a readable Schema XML file: " + file);
		}
		final byte[] bytes = Files.readAllBytes(file);
		final String xml = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
		validateXml(xml);
		final DbCommonObject<?> root = SchemaUtils.readXml(new StringReader(xml));
		return new SchemaXmlInput(file.toAbsolutePath().normalize(), root, fingerprint(bytes));
	}

	/**
	 * @param bytes file content
	 * @return the hash used to notice a changed file
	 */
	public static String fingerprint(final byte[] bytes) {
		return "sha256:" + MessageDigests.SHA256.checksumAsString(bytes);
	}

	private static void validateXml(final String xml) throws IOException {
		final var factory = XMLInputFactory.newFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		try {
			final var reader = factory.createXMLStreamReader(new StringReader(xml));
			try {
				while (reader.hasNext()) {
					if (reader.next() == XMLStreamConstants.DTD) {
						throw new IllegalArgumentException("Schema XML must not contain a DOCTYPE.");
					}
				}
			} finally {
				reader.close();
			}
		} catch (final XMLStreamException exception) {
			throw new IOException("Invalid Schema XML: " + exception.getMessage(), exception);
		}
	}
}
