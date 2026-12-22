/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.schema.CoreSchema;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLParser;
import tools.jackson.dataformat.yaml.YAMLReadFeature;
import tools.jackson.dataformat.yaml.YAMLSchema;

/** Flat object records. Scalar lexemes are converted by the target Schema. */
final class ObjectFileReader implements ImportReader {

	private static final int MAX_COLUMNS = 4096;
	private static final StreamReadConstraints CONSTRAINTS = StreamReadConstraints.builder()
			.maxStringLength(DelimitedReader.MAX_FIELD_LENGTH).maxNameLength(65536).maxNumberLength(10000)
			.maxNestingDepth(4).build();
	private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder().streamReadConstraints(CONSTRAINTS)
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
	private static final YAMLMapper YAML = YAMLMapper
			.builder(YAMLFactory.builder().streamReadConstraints(CONSTRAINTS)
					.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
					.loadSettings(LoadSettings.builder().setSchema(new CoreSchema()).setCodePointLimit(64 * 1024 * 1024)
							.build())
					.disable(YAMLReadFeature.EMPTY_STRING_AS_NULL).yamlSchema(YAMLSchema.CORE).build())
			.build();

	private final boolean yaml;
	private final MessageDigest digest;
	private final BufferedReader input;
	private JsonParser parser;
	private long line;
	private boolean started;
	private boolean ended;
	private String fingerprint;

	ObjectFileReader(final Path path, final FileImport settings, final ImportFormat format) throws IOException {
		yaml = format == ImportFormat.YAML;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		input = new BufferedReader(new InputStreamReader(new DigestInputStream(Files.newInputStream(path), digest),
				settings.charset().newDecoder().onMalformedInput(CodingErrorAction.REPORT)
						.onUnmappableCharacter(CodingErrorAction.REPORT)));
	}

	@Override
	public Line read() throws IOException {
		if (ended)
			return null;
		try {
			final Map<String, Object> object = nextObject();
			if (object == null) {
				finish();
				return null;
			}
			return new Line(line, new ArrayList<>(object.values()), List.copyOf(object.keySet()));
		} catch (final JacksonException e) {
			if (yaml && e.getLocation() != null)
				line = e.getLocation().getLineNr();
			throw new MalformedException(Math.max(1, line),
					yaml ? "Invalid YAML record or parser limit exceeded (64 Mi code points per document)"
							: "Invalid JSONL record",
					e);
		}
	}

	private Map<String, Object> nextObject() throws IOException {
		if (yaml) {
			if (!started) {
				parser = YAML.createParser(input);
				started = true;
				if (parser.nextToken() != JsonToken.START_ARRAY)
					throw malformed("YAML must contain one sequence of mappings");
				checkYaml();
			}
			final JsonToken token = parser.nextToken();
			line = parser.currentTokenLocation().getLineNr();
			checkYaml();
			if (token == JsonToken.END_ARRAY) {
				if (parser.nextToken() != null)
					throw malformed("Only one YAML document is supported");
				return null;
			}
			return object(parser, token);
		}
		final String text = nextLine();
		if (text == null)
			return null;
		try (JsonParser json = JSON.createParser(text)) {
			final Map<String, Object> object = object(json, json.nextToken());
			if (json.nextToken() != null)
				throw malformed("JSONL requires exactly one object per line");
			return object;
		}
	}

	/**
	 * Bounded physical lines, accepting LF, CRLF and CR; blank lines are invalid.
	 */
	private String nextLine() throws IOException {
		final StringBuilder text = new StringBuilder();
		int character;
		while ((character = input.read()) != -1) {
			if (character == '\n')
				break;
			if (character == '\r') {
				input.mark(1);
				if (input.read() != '\n')
					input.reset();
				break;
			}
			if (text.length() >= DelimitedReader.MAX_FIELD_LENGTH)
				throw new MalformedException(line + 1, "JSONL record exceeds the 16 MiB character limit", null);
			text.append((char) character);
		}
		if (character == -1 && text.isEmpty())
			return null;
		line++;
		if (line == 1 && !text.isEmpty() && text.charAt(0) == '\uFEFF')
			text.deleteCharAt(0);
		return text.toString();
	}

	private Map<String, Object> object(final JsonParser json, final JsonToken first) throws IOException {
		if (first != JsonToken.START_OBJECT)
			throw malformed("Expected a flat record object");
		final Map<String, Object> values = new LinkedHashMap<>();
		JsonToken token;
		while ((token = json.nextToken()) != JsonToken.END_OBJECT) {
			if (token != JsonToken.PROPERTY_NAME)
				throw malformed("Expected a field name");
			if (yaml)
				checkYaml();
			final String name = json.currentName();
			if (yaml && name.equals("<<"))
				throw malformed("YAML merge keys are unsupported");
			if (name.isBlank() || values.containsKey(name))
				throw malformed("Blank or repeated record field");
			if (values.size() >= MAX_COLUMNS)
				throw malformed("Record exceeds the 4096 field limit");
			token = json.nextToken();
			if (yaml)
				checkYaml();
			final Object value;
			if (token == JsonToken.VALUE_NULL)
				value = null;
			else if (token == JsonToken.VALUE_STRING || token == JsonToken.VALUE_NUMBER_INT
					|| token == JsonToken.VALUE_NUMBER_FLOAT || token == JsonToken.VALUE_TRUE
					|| token == JsonToken.VALUE_FALSE) {
				value = json.getString();
				if (((String) value).length() > DelimitedReader.MAX_FIELD_LENGTH)
					throw malformed("Record field exceeds the length limit");
			} else
				throw malformed("Nested objects, sequences and non-scalar values are unsupported");
			values.put(name, value);
		}
		return values;
	}

	private void checkYaml() throws IOException {
		final YAMLParser yamlParser = (YAMLParser) parser;
		if (yamlParser.isCurrentAlias() || yamlParser.getObjectId() != null || yamlParser.getRawTag() != null)
			throw malformed("YAML aliases, anchors and explicit tags are unsupported");
	}

	private MalformedException malformed(final String detail) {
		return new MalformedException(Math.max(1, line), detail, null);
	}

	private void finish() {
		ended = true;
		fingerprint = HexFormat.of().formatHex(digest.digest());
	}

	@Override
	public String fingerprint() {
		if (!ended)
			throw new IllegalStateException("Read all records first");
		return fingerprint;
	}

	@Override
	public void close() throws IOException {
		IOException failure = null;
		try {
			if (parser != null)
				parser.close();
		} catch (final JacksonException e) {
			failure = new IOException("Cannot close YAML parser", e);
		}
		try {
			input.close();
		} catch (final IOException e) {
			if (failure == null)
				failure = e;
			else
				failure.addSuppressed(e);
		}
		if (failure != null)
			throw failure;
	}
}
