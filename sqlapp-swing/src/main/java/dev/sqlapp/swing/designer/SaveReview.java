/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.io.StringReader;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

import com.github.difflib.DiffUtils;
import com.github.difflib.UnifiedDiffUtils;

import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.swing.SchemaXmlInput;

/**
 * What saving does to an existing Schema XML file. Rewriting the unchanged model
 * already changes a file, for example because comments are not kept; that part
 * is separate from the changes of the user.
 *
 * @param changes   differences made by the user, as a unified diff
 * @param rewriting differences that come only from rewriting
 * @param lost      content of the file that is not written again
 */
record SaveReview(List<String> changes, List<String> rewriting, List<String> lost) {
	/** Above this number of lines a diff is slow and nobody reads it. */
	private static final int MAX_LINES = 60_000;
	private static final int MAX_DIFFERENCES = 5_000;

	/** @return Schema XML of the model, with the line ends of the original file */
	static byte[] content(final DbCommonObject<?> root, final Path original) throws IOException {
		final var stream = new ByteArrayOutputStream();
		try {
			root.writeXml(stream);
		} catch (final XMLStreamException e) {
			throw new IOException("The Schema XML cannot be written: " + e.getMessage(), e);
		}
		if (original == null || !Files.exists(original) || !Files.readString(original).contains("\r\n"))
			return stream.toByteArray();
		return stream.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").replace("\n", "\r\n")
				.getBytes(StandardCharsets.UTF_8);
	}

	static SaveReview of(final Path file, final byte[] content) throws IOException {
		final String original = Files.readString(file);
		final String rewritten = new String(content(SchemaXmlInput.read(file).root(), null), StandardCharsets.UTF_8);
		final String changed = new String(content, StandardCharsets.UTF_8);
		return new SaveReview(diff(rewritten, changed), diff(original, rewritten), lost(original, rewritten));
	}

	private static List<String> diff(final String before, final String after) {
		final List<String> from = before.lines().toList();
		final List<String> to = after.lines().toList();
		if (from.equals(to))
			return List.of();
		// Skip the common ends, which are nearly the whole file.
		int start = 0;
		while (start < from.size() && start < to.size() && from.get(start).equals(to.get(start)))
			start++;
		int end = 0;
		while (end < from.size() - start && end < to.size() - start
				&& from.get(from.size() - 1 - end).equals(to.get(to.size() - 1 - end)))
			end++;
		final int first = Math.max(0, start - 3);
		final int last = Math.max(0, end - 3);
		final List<String> fromPart = from.subList(first, from.size() - last);
		final List<String> toPart = to.subList(first, to.size() - last);
		if (fromPart.size() + toPart.size() > MAX_LINES)
			return List.of("The differences are too large to be shown: lines " + (first + 1) + " to "
					+ (from.size() - last) + " of the file.");
		final List<String> lines = UnifiedDiffUtils.generateUnifiedDiff("before", "after", fromPart,
				DiffUtils.diff(fromPart, toPart), 2);
		// The first two lines name the files.
		final List<String> result = new ArrayList<>(lines.subList(2, Math.min(lines.size(), MAX_DIFFERENCES)));
		if (lines.size() > MAX_DIFFERENCES)
			result.add("(" + (lines.size() - MAX_DIFFERENCES) + " more lines)");
		return result;
	}

	private static List<String> lost(final String original, final String rewritten) throws IOException {
		final Map<String, Integer> remaining = items(original);
		items(rewritten).forEach((item, count) -> remaining.merge(item, -count, Integer::sum));
		final List<String> result = new ArrayList<>();
		remaining.forEach((item, count) -> {
			if (count > 0)
				result.add(item + (count == 1 ? "" : " (" + count + " times)"));
		});
		return result;
	}

	/** Counts comments, elements and attributes with their values. */
	private static Map<String, Integer> items(final String xml) throws IOException {
		final Map<String, Integer> result = new TreeMap<>();
		final var factory = XMLInputFactory.newFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		try {
			final var reader = factory.createXMLStreamReader(new StringReader(xml));
			while (reader.hasNext()) {
				final int event = reader.next();
				if (event == XMLStreamConstants.COMMENT) {
					result.merge("Comment", 1, Integer::sum);
				} else if (event == XMLStreamConstants.START_ELEMENT) {
					final String element = reader.getLocalName();
					result.merge("Element " + element, 1, Integer::sum);
					for (int i = 0; i < reader.getAttributeCount(); i++)
						result.merge("Attribute " + reader.getAttributeLocalName(i) + " of " + element, 1,
								Integer::sum);
				}
			}
			reader.close();
		} catch (final XMLStreamException e) {
			throw new IOException("Invalid Schema XML: " + e.getMessage(), e);
		}
		return result;
	}
}
