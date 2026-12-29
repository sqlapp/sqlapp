/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.jdbc.client.EntityGenerationResult;
import dev.sqlapp.jdbc.client.EntityGenerationResult.TableIdentity;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Plans and publishes owned sources, retaining the previous manifest until last. */
final class EntitySourceFiles {

	static final String MANIFEST = "sqlapp-entities-manifest.json";
	private static final String ARTIFACT = "sqlapp.entities-manifest";
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(SerializationFeature.INDENT_OUTPUT).build();

	enum Kind {
		CREATE, REPLACE, DELETE, UNCHANGED, RECOVER
	}

	record Action(String relativePath, Kind kind, String expectedHash, String desiredText) {
	}

	record Entry(String path, String contentHash, TableIdentity table) {
	}

	@FunctionalInterface
	interface PublicationStep {
		void completed(String relativePath) throws IOException;
	}

	private final Path root;
	private final Path realRoot;
	private final List<Action> actions = new ArrayList<>();
	private final List<String> completed = new ArrayList<>();
	private final Map<String, Path> staged = new LinkedHashMap<>();
	private final String manifestText;
	private final String oldManifestHash;
	private final boolean manifestChanged;
	private boolean published;

	EntitySourceFiles(final Path directory, final EntityGenerationResult result, final String inputFingerprint,
			final String configFingerprint, final List<Path> inputs) throws IOException {
		root = directory.toAbsolutePath().normalize();
		realRoot = physical(root);
		validateInputs(inputs);
		final Path manifest = resolve(MANIFEST);
		final Map<String, Entry> old;
		try {
			oldManifestHash = currentHash(manifest);
			old = readManifest(manifest);
		} catch (final IOException e) {
			throw new CommandException("Cannot read " + manifest
					+ "; check access and restore a valid UTF-8 manifest from version control", e);
		}
		final Map<String, Entry> desired = new LinkedHashMap<>();
		final Map<String, String> texts = new LinkedHashMap<>();
		result.sources().forEach(source -> {
			desired.put(source.relativePath(), new Entry(source.relativePath(), hash(source.source()), source.table()));
			texts.put(source.relativePath(), source.source());
		});
		validatePortablePaths(desired.keySet(), false);
		plan(old, desired, texts);
		manifestText = manifest(result, inputFingerprint, configFingerprint, desired.values());
		manifestChanged = !hash(manifestText).equals(oldManifestHash);
	}

	List<Action> actions() {
		return List.copyOf(actions);
	}

	List<String> completed() {
		return List.copyOf(completed);
	}

	List<String> pending() {
		final List<String> pending = actions.stream().filter(a -> a.kind() != Kind.UNCHANGED)
				.map(Action::relativePath).filter(p -> !completed.contains(p)).collect(java.util.stream.Collectors.toList());
		if (manifestChanged && !published) {
			pending.add(MANIFEST);
		}
		return List.copyOf(pending);
	}

	boolean published() {
		return published;
	}

	private void validateInputs(final List<Path> inputs) throws IOException {
		for (final Path input : inputs) {
			final Path actual = physical(input.toAbsolutePath().normalize());
			if (actual.startsWith(realRoot) || realRoot.startsWith(actual)) {
				throw new CommandException("Input/config and outputDirectory overlap: " + input
						+ "; use a separate generated-source directory");
			}
		}
	}

	private void plan(final Map<String, Entry> old, final Map<String, Entry> desired,
			final Map<String, String> texts) throws IOException {
		final List<String> conflicts = new ArrayList<>();
		final Set<String> names = new LinkedHashSet<>(desired.keySet());
		names.addAll(old.keySet());
		final Map<Path, Entry> physicalOld = new LinkedHashMap<>();
		final Map<Path, String> physicalDesired = new LinkedHashMap<>();
		for (final Entry entry : old.values()) {
			try {
				final Entry alias = physicalOld.putIfAbsent(physical(resolve(entry.path())), entry);
				if (alias != null) {
					conflicts.add("Managed paths refer to the same physical file: " + alias.path() + " and " + entry.path());
				}
			} catch (final IOException | CommandException e) {
				conflicts.add(entry.path() + ": " + e.getMessage());
			}
		}
		for (final String name : desired.keySet()) {
			try {
				final String alias = physicalDesired.putIfAbsent(physical(resolve(name)), name);
				if (alias != null) {
					conflicts.add("Paths refer to the same physical file: " + alias + " and " + name);
				}
			} catch (final IOException | CommandException e) {
				conflicts.add(name + ": " + e.getMessage());
			}
		}
		for (final String name : names) {
			try {
				final Path target = resolve(name);
				final Path actual = physical(target);
				final Entry next = desired.get(name);
				if (next == null && physicalDesired.containsKey(actual)) {
					// A case-only rename on a case-insensitive filesystem replaces
					// the same file; do not delete it as an obsolete second path.
					continue;
				}
				final String current = currentHash(target);
				final Entry prior = old.containsKey(name) ? old.get(name) : physicalOld.get(actual);
				if (next != null && next.contentHash().equals(current)) {
					actions.add(new Action(name, Kind.UNCHANGED, current, texts.get(name)));
				} else if (current != null && (prior == null || !prior.contentHash().equals(current))) {
					conflicts.add(name + ": edited or conflicting file; preserve edits elsewhere if needed,"
							+ " delete this file, then rerun");
				} else if (next == null) {
					actions.add(new Action(name, current == null ? Kind.UNCHANGED : Kind.DELETE, current, null));
				} else {
					final Kind kind = current != null ? Kind.REPLACE : prior == null ? Kind.CREATE : Kind.RECOVER;
					actions.add(new Action(name, kind, current, texts.get(name)));
				}
			} catch (final IOException | CommandException e) {
				conflicts.add(name + ": " + e.getMessage());
			}
		}
		if (!conflicts.isEmpty()) {
			throw new CommandException("Entity publication conflicts:\n" + String.join("\n", conflicts));
		}
	}

	void publish(final PublicationStep step) throws IOException {
		Throwable failure = null;
		try {
			revalidatePlan();
			for (final Action action : actions) {
				if (action.kind() != Kind.UNCHANGED && action.desiredText() != null) {
					stage(action.relativePath(), action.desiredText());
				}
			}
			if (manifestChanged) {
				stage(MANIFEST, manifestText);
			}
			// Validate everything again before the first source mutation.
			revalidatePlan();
			for (final Action action : actions) {
				if (action.kind() == Kind.UNCHANGED) {
					continue;
				}
				revalidate(action.relativePath(), action.expectedHash());
				if (action.kind() == Kind.DELETE) {
					Files.delete(resolve(action.relativePath()));
				} else {
					replace(staged.get(action.relativePath()), resolve(action.relativePath()));
				}
				completed.add(action.relativePath());
				step.completed(action.relativePath());
			}
			revalidate(MANIFEST, oldManifestHash);
			// Recheck sources before recording successful ownership.
			for (final Action action : actions) {
				revalidate(action.relativePath(), action.desiredText() == null ? null : hash(action.desiredText()));
			}
			if (manifestChanged) {
				replace(staged.get(MANIFEST), resolve(MANIFEST));
				completed.add(MANIFEST);
			}
			published = true;
			if (manifestChanged) {
				step.completed(MANIFEST);
			}
		} catch (final IOException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			IOException cleanup = null;
			for (final Path file : staged.values()) {
				try {
					Files.deleteIfExists(file);
				} catch (final IOException e) {
					if (cleanup == null) {
						cleanup = e;
					} else {
						cleanup.addSuppressed(e);
					}
				}
			}
			if (cleanup != null) {
				if (failure != null) {
					failure.addSuppressed(cleanup);
				} else {
					throw cleanup;
				}
			}
		}
	}

	private void stage(final String name, final String text) throws IOException {
		final Path target = resolve(name);
		Files.createDirectories(target.getParent());
		resolve(name);
		final Path temporary = Files.createTempFile(target.getParent(), ".sqlapp-entities-", ".tmp");
		staged.put(name, temporary);
		Files.writeString(temporary, text, StandardCharsets.UTF_8);
	}

	private void revalidatePlan() throws IOException {
		for (final Action action : actions) {
			revalidate(action.relativePath(), action.expectedHash());
		}
		revalidate(MANIFEST, oldManifestHash);
	}

	private void revalidate(final String name, final String expected) throws IOException {
		if (!Objects.equals(expected, currentHash(resolve(name)))) {
			throw new CommandException(name + ": changed since planning; serialize generation and rerun");
		}
	}

	private static void replace(final Path from, final Path to) throws IOException {
		try {
			Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (final AtomicMoveNotSupportedException e) {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private Path resolve(final String name) throws IOException {
		if (name.equals(MANIFEST)) {
			return contained(root.resolve(name));
		}
		validateSourcePath(name, false);
		return contained(root.resolve(name));
	}

	private Path contained(final Path path) throws IOException {
		if (!physical(path).startsWith(realRoot)) {
			throw new CommandException("Path escapes outputDirectory through a symlink/junction: " + path);
		}
		for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
			if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(parent)) {
				throw new CommandException("Expected a directory in output path: " + parent);
			}
		}
		return path;
	}

	/** Resolves existing ancestors, including junctions, without creating directories. */
	static Path physical(final Path path) throws IOException {
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
			return path.toRealPath();
		}
		final Path parent = path.getParent();
		return parent == null ? path : physical(parent).resolve(path.getFileName()).normalize();
	}

	private static void validateSourcePath(final String name, final boolean fromManifest) {
		if (name == null || !name.endsWith(".java") || name.startsWith("/") || name.contains("\\")) {
			throw invalidPath("invalid relative source path " + name, fromManifest);
		}
		for (final String segment : name.split("/", -1)) {
			if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || segment.endsWith(".")
					|| segment.endsWith(" ") || segment.matches(".*[<>:\"|?*].*")
					|| segment.codePoints().anyMatch(Character::isISOControl)
					|| segment.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?")) {
				throw invalidPath("unsafe relative source path " + name, fromManifest);
			}
		}
	}

	private static void validatePortablePaths(final Set<String> names, final boolean fromManifest) {
		final Map<String, String> seen = new LinkedHashMap<>();
		for (final String name : names) {
			validateSourcePath(name, fromManifest);
			final String key = Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
			final String previous = seen.putIfAbsent(key, name);
			if (previous != null) {
				throw invalidPath("colliding paths " + previous + " and " + name, fromManifest);
			}
		}
	}

	private static String currentHash(final Path file) throws IOException {
		if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
			return null;
		}
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			throw new CommandException("Expected a regular UTF-8 file: " + file);
		}
		return hash(Files.readString(file, StandardCharsets.UTF_8));
	}

	static String hash(final String text) {
		return FingerprintBuilder.sha256(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
	}

	private static Map<String, Entry> readManifest(final Path file) throws IOException {
		final Map<String, Entry> entries = new LinkedHashMap<>();
		if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
			return entries;
		}
		try {
			final JsonNode root = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
			keys(root, Set.of("artifactType", "formatVersion", "generatorFormatVersion", "inputFingerprint",
					"configFingerprint", "planFingerprint", "sources"));
			if (!ARTIFACT.equals(requiredText(root, "artifactType")) || !version(root, "formatVersion", 1)
					|| !version(root, "generatorFormatVersion", EntityGenerationResult.FORMAT_VERSION)) {
				throw invalidManifest("unsupported artifact or format version");
			}
			for (final String key : List.of("inputFingerprint", "configFingerprint", "planFingerprint")) {
				fingerprint(requiredText(root, key));
			}
			final JsonNode sources = root.path("sources");
			if (!sources.isArray() || sources.isEmpty()) {
				throw invalidManifest("sources must be a nonempty list");
			}
			for (final JsonNode source : sources) {
				keys(source, Set.of("path", "contentHash", "table"));
				final String path = requiredText(source, "path");
				validateSourcePath(path, true);
				final String hash = requiredText(source, "contentHash");
				fingerprint(hash);
				final JsonNode table = source.path("table");
				keys(table, Set.of("catalog", "schema", "name"));
				final TableIdentity identity = new TableIdentity(qualifier(table, "catalog"), qualifier(table, "schema"),
						requiredText(table, "name"));
				if (entries.putIfAbsent(path, new Entry(path, hash, identity)) != null) {
					throw invalidManifest("duplicate source path " + path);
				}
			}
			validatePortablePaths(entries.keySet(), true);
			if (entries.values().stream().map(Entry::table).distinct().count() != entries.size()) {
				throw invalidManifest("duplicate table identity");
			}
			return entries;
		} catch (final tools.jackson.core.JacksonException e) {
			throw invalidManifest("invalid JSON: " + e.getMessage());
		}
	}

	private static void keys(final JsonNode node, final Set<String> keys) {
		if (node == null || !node.isObject() || node.size() != keys.size()
				|| node.properties().stream().anyMatch(entry -> !keys.contains(entry.getKey()))) {
			throw invalidManifest("missing or unknown fields; expected " + keys);
		}
	}

	private static boolean version(final JsonNode root, final String key, final int expected) {
		return root.path(key).isIntegralNumber() && root.path(key).toString().equals(Integer.toString(expected));
	}

	private static String requiredText(final JsonNode root, final String key) {
		if (!root.path(key).isString() || root.path(key).asString().isBlank()) {
			throw invalidManifest("expected nonblank " + key);
		}
		return root.path(key).asString();
	}

	private static String qualifier(final JsonNode root, final String key) {
		final JsonNode value = root.path(key);
		if (value.isNull()) {
			return null;
		}
		if (!value.isString()) {
			throw invalidManifest("expected a string or null for " + key);
		}
		return value.asString();
	}

	private static void fingerprint(final String value) {
		if (!value.matches("sha256:[0-9a-f]{64}")) {
			throw invalidManifest("invalid SHA-256 fingerprint " + value);
		}
	}

	private static CommandException invalidManifest(final String detail) {
		return new CommandException("Invalid " + MANIFEST + ": " + detail
				+ "; restore a valid manifest from version control; ownership cannot be inferred from corrupt data");
	}

	private static CommandException invalidPath(final String detail, final boolean fromManifest) {
		return fromManifest ? invalidManifest(detail)
				: new CommandException("Invalid generated source path: " + detail
						+ "; set packageName and table className overrides to portable Java names");
	}

	private static String manifest(final EntityGenerationResult result, final String inputFingerprint,
			final String configFingerprint, final java.util.Collection<Entry> entries) {
		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("artifactType", ARTIFACT);
		root.put("formatVersion", 1);
		root.put("generatorFormatVersion", EntityGenerationResult.FORMAT_VERSION);
		root.put("inputFingerprint", inputFingerprint);
		root.put("configFingerprint", configFingerprint);
		root.put("planFingerprint", result.planFingerprint());
		root.put("sources", entries.stream().map(entry -> {
			final Map<String, Object> source = new LinkedHashMap<>();
			source.put("path", entry.path());
			source.put("contentHash", entry.contentHash());
			source.put("table", entry.table());
			return source;
		}).toList());
		return JSON.writeValueAsString(root).replace("\r\n", "\n") + "\n";
	}
}
