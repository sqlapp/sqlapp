/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.jdbc.client.EntityGenerationResult;
import dev.sqlapp.jdbc.client.EntityGenerationResult.SourceUnit;
import dev.sqlapp.jdbc.client.EntityGenerationResult.TableIdentity;
import tools.jackson.databind.json.JsonMapper;

class EntitySourceFilesTest {

	@TempDir
	Path directory;

	private static final String HASH = "sha256:" + "a".repeat(64);

	private EntitySourceFiles plan(final Map<String, String> texts) throws IOException {
		final List<SourceUnit> units = texts.entrySet().stream().map(entry -> {
			final TableIdentity table = new TableIdentity(null, "PUBLIC", entry.getKey());
			return new SourceUnit(table, table, entry.getKey(), entry.getKey(), entry.getValue(), List.of());
		}).toList();
		return new EntitySourceFiles(directory.resolve("out"), new EntityGenerationResult(units, List.of(), HASH),
				HASH, HASH, List.of());
	}

	private void publish(final Map<String, String> texts) throws IOException {
		plan(texts).publish(path -> { });
	}

	private Path output(final String path) {
		return directory.resolve("out").resolve(path);
	}

	@Test
	void deterministicRerunKeepsCrLfAndUnrelatedFiles() throws Exception {
		final Map<String, String> texts = Map.of("example/A.java", "first\nsecond\n");
		final EntitySourceFiles preview = plan(texts);
		assertFalse(Files.exists(output("")));
		assertEquals(EntitySourceFiles.Kind.CREATE, preview.actions().getFirst().kind());
		preview.publish(path -> { });
		final byte[] manifest = Files.readAllBytes(output(EntitySourceFiles.MANIFEST));
		Files.writeString(output("example/A.java"), "first\r\nsecond\r\n");
		Files.writeString(output("handwritten.txt"), "keep");
		final EntitySourceFiles rerun = plan(texts);
		assertEquals(EntitySourceFiles.Kind.UNCHANGED, rerun.actions().getFirst().kind());
		rerun.publish(path -> { });
		assertEquals("first\r\nsecond\r\n", Files.readString(output("example/A.java")));
		assertArrayEquals(manifest, Files.readAllBytes(output(EntitySourceFiles.MANIFEST)));
		assertEquals("keep", Files.readString(output("handwritten.txt")));
		assertTrue(rerun.published());
		assertTrue(rerun.pending().isEmpty());
	}

	@Test
	void noOpPublicationHasNoWritesOrPublicationSteps() throws Exception {
		final Map<String, String> desired = Map.of("A.java", "a");
		publish(desired);
		final var timestamp = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L);
		Files.setLastModifiedTime(output(""), timestamp);
		final var before = Files.getLastModifiedTime(output(""));
		final var files = plan(desired);
		assertTrue(files.pending().isEmpty());
		files.publish(path -> fail("No-op must not publish " + path));
		assertTrue(files.completed().isEmpty());
		assertTrue(files.pending().isEmpty());
		assertEquals(before, Files.getLastModifiedTime(output("")));
	}

	@Test
	void missingSourceRecoveryDoesNotPublishAnUnchangedManifest() throws Exception {
		final Map<String, String> desired = Map.of("A.java", "a");
		publish(desired);
		Files.delete(output("A.java"));
		final var files = plan(desired);
		assertEquals(List.of("A.java"), files.pending());
		files.publish(path -> assertEquals("A.java", path));
		assertEquals(List.of("A.java"), files.completed());
		assertTrue(files.pending().isEmpty());
	}

	@Test
	void rejectsInternalFileSymlinksWithoutTouchingTheirTargets() throws Exception {
		Files.createDirectories(output(""));
		final Path target = Files.writeString(output("Handwritten.java"), "a");
		fileLink(output("A.java"), target);
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertEquals("a", Files.readString(target));
		assertTrue(Files.isSymbolicLink(output("A.java")));
	}

	@Test
	void rejectsInternalManifestSymlinks() throws Exception {
		publish(Map.of("A.java", "a"));
		final Path manifest = output(EntitySourceFiles.MANIFEST);
		final Path target = Files.move(manifest, output("handwritten.json"));
		final byte[] before = Files.readAllBytes(target);
		fileLink(manifest, target);
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertArrayEquals(before, Files.readAllBytes(target));
	}

	@Test
	void nonexistentWindowsRootDoesNotCauseRecursionFailure() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
		Path missing = null;
		for (char drive = 'Z'; drive >= 'D'; drive--) {
			final Path candidate = Path.of(drive + ":/");
			if (!Files.exists(candidate)) {
				missing = candidate;
				break;
			}
		}
		org.junit.jupiter.api.Assumptions.assumeTrue(missing != null);
		assertEquals(missing.resolve("out"), EntitySourceFiles.physical(missing.resolve("out")));
	}

	private static void fileLink(final Path link, final Path target) throws IOException {
		try {
			Files.createSymbolicLink(link, target);
		} catch (final java.nio.file.FileSystemException | UnsupportedOperationException e) {
			org.junit.jupiter.api.Assumptions.abort("File symlinks require host permission: " + e.getMessage());
		}
	}

	@Test
	void editsAreAggregatedAndDeletionRecoversMissingManagedFiles() throws Exception {
		final Map<String, String> texts = Map.of("A.java", "a\n", "B.java", "b\n");
		publish(texts);
		final byte[] manifest = Files.readAllBytes(output(EntitySourceFiles.MANIFEST));
		Files.writeString(output("A.java"), "edit a");
		Files.writeString(output("B.java"), "edit b");
		final CommandException error = assertThrows(CommandException.class, () -> plan(texts));
		assertTrue(error.getMessage().contains("A.java"));
		assertTrue(error.getMessage().contains("B.java"));
		assertTrue(error.getMessage().contains("delete this file, then rerun"));
		assertArrayEquals(manifest, Files.readAllBytes(output(EntitySourceFiles.MANIFEST)));
		Files.delete(output("A.java"));
		Files.delete(output("B.java"));
		final EntitySourceFiles recovered = plan(texts);
		assertTrue(recovered.actions().stream().allMatch(a -> a.kind() == EntitySourceFiles.Kind.RECOVER));
		recovered.publish(path -> { });
		assertEquals("a\n", Files.readString(output("A.java")));
	}

	@Test
	void obsoleteEditsBlockDeletionAndUntrackedFilesAreNeverDeleted() throws Exception {
		publish(Map.of("A.java", "a", "B.java", "b"));
		Files.writeString(output("B.java"), "edited");
		Files.writeString(output("Unrelated.java"), "handwritten");
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "new a")));
		Files.delete(output("B.java"));
		publish(Map.of("A.java", "new a"));
		assertFalse(Files.exists(output("B.java")));
		assertEquals("handwritten", Files.readString(output("Unrelated.java")));
	}

	@Test
	void missingManifestAdoptsMatchingTargetsAndRefusesConflictingOnes() throws Exception {
		Files.createDirectories(output(""));
		Files.writeString(output("A.java"), "a");
		assertEquals(EntitySourceFiles.Kind.UNCHANGED, plan(Map.of("A.java", "a")).actions().getFirst().kind());
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "changed")));
		publish(Map.of("A.java", "a"));
		Files.delete(output(EntitySourceFiles.MANIFEST));
		publish(Map.of("A.java", "a"));
		assertTrue(Files.isRegularFile(output(EntitySourceFiles.MANIFEST)));
	}

	@Test
	void eachPublicationStepCanBeInterruptedAndConverges() throws Exception {
		final Map<String, String> before = new LinkedHashMap<>();
		before.put("A.java", "old a");
		before.put("Obsolete.java", "old obsolete");
		final Map<String, String> desired = new LinkedHashMap<>();
		desired.put("A.java", "new a");
		desired.put("New.java", "new");
		for (int stop = 0; stop < 4; stop++) {
			publish(before);
			final byte[] baseline = Files.readAllBytes(output(EntitySourceFiles.MANIFEST));
			final EntitySourceFiles files = plan(desired);
			final int failAt = stop;
			final List<String> steps = new ArrayList<>();
			assertThrows(IOException.class, () -> files.publish(path -> {
				steps.add(path);
				if (steps.size() == failAt + 1) {
					throw new IOException("injected interruption");
				}
			}));
			assertEquals(stop + 1, files.completed().size());
			if (stop < 3) {
				assertArrayEquals(baseline, Files.readAllBytes(output(EntitySourceFiles.MANIFEST)));
				assertFalse(files.pending().isEmpty());
			}
			publish(desired);
			assertEquals("new a", Files.readString(output("A.java")));
			assertEquals("new", Files.readString(output("New.java")));
			assertFalse(Files.exists(output("Obsolete.java")));
			try (var paths = Files.walk(output(""))) {
				assertFalse(paths.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
			}
		}
	}

	@Test
	void firstPublicationCanBeInterruptedBeforeManifestAndRerun() throws Exception {
		final Map<String, String> desired = Map.of("A.java", "a");
		assertThrows(IOException.class, () -> plan(desired).publish(path -> {
			throw new IOException("stop");
		}));
		assertFalse(Files.exists(output(EntitySourceFiles.MANIFEST)));
		publish(desired);
	}

	@Test
	void caseOnlyClassRenamePublishesWithoutDeletingTheReplacement() throws Exception {
		publish(Map.of("A.java", "old A"));
		publish(Map.of("a.java", "new a"));
		assertEquals("new a", Files.readString(output("a.java")));
		assertEquals(EntitySourceFiles.Kind.UNCHANGED, plan(Map.of("a.java", "new a")).actions().getFirst().kind());
	}

	@Test
	void changedInputsAfterInterruptionDoNotAdoptUnrecordedDifferentContent() throws Exception {
		publish(Map.of("A.java", "old"));
		assertThrows(IOException.class, () -> plan(Map.of("A.java", "interrupted")).publish(path -> {
			throw new IOException("stop before manifest");
		}));
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "different input")));
		Files.delete(output("A.java"));
		publish(Map.of("A.java", "different input"));
	}

	@Test
	void revalidatesAllContentBeforeMutationAndDoesNotIgnoreBom() throws Exception {
		publish(Map.of("A.java", "a"));
		final EntitySourceFiles files = plan(Map.of("A.java", "new a"));
		Files.writeString(output("A.java"), "changed after planning");
		assertThrows(CommandException.class, () -> files.publish(path -> { }));
		assertEquals("changed after planning", Files.readString(output("A.java")));
		Files.writeString(output("A.java"), "\ufeffa");
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
	}

	@Test
	void stalePlanFailsBeforeCreatingStagingDirectories() throws Exception {
		publish(Map.of("A.java", "old"));
		final var files = plan(Map.of("A.java", "new", "new/package/B.java", "b"));
		Files.writeString(output("A.java"), "changed after planning");
		final var timestamp = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L);
		Files.setLastModifiedTime(output(""), timestamp);
		final var before = Files.getLastModifiedTime(output(""));
		assertThrows(CommandException.class, () -> files.publish(path -> fail("Must not publish " + path)));
		assertFalse(Files.exists(output("new")));
		assertEquals(before, Files.getLastModifiedTime(output("")));
		assertTrue(files.completed().isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = { "../Escape.java", "/Escape.java", "C:/Escape.java", "x/../../Escape.java",
			"x\\Escape.java", "./A.java", "x//A.java", "NUL.java", "x./A.java" })
	void rejectsManifestPathEscapes(final String path) throws Exception {
		publish(Map.of("A.java", "a"));
		final Path file = output(EntitySourceFiles.MANIFEST);
		final String text = Files.readString(file);
		Files.writeString(file, text.replace("A.java", path.replace("\\", "\\\\")));
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertEquals("a", Files.readString(output("A.java")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "null", "{}", "[]", "{broken", "{\"formatVersion\":1,\"formatVersion\":1}" })
	void rejectsBrokenManifest(final String manifest) throws Exception {
		Files.createDirectories(output(""));
		Files.writeString(output(EntitySourceFiles.MANIFEST), manifest);
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertFalse(Files.exists(output("A.java")));
	}

	@Test
	void rejectsInvalidManifestFieldsAndUnsupportedVersions() throws Exception {
		publish(Map.of("A.java", "a"));
		final Path file = output(EntitySourceFiles.MANIFEST);
		final String valid = Files.readString(file);
		final JsonMapper json = JsonMapper.builder().build();
		for (final String field : List.of("artifactType", "formatVersion", "generatorFormatVersion",
				"inputFingerprint", "configFingerprint", "planFingerprint", "sources")) {
			final var root = (tools.jackson.databind.node.ObjectNode) json.readTree(valid);
			root.remove(field);
			Files.writeString(file, json.writeValueAsString(root));
			assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")), field);
		}
		Files.writeString(file, valid.replace("\"formatVersion\" : 1", "\"formatVersion\" : 999"));
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
	}

	@Test
	void invalidUtf8ManifestNamesTheFileAndRecovery() throws Exception {
		Files.createDirectories(output(""));
		Files.write(output(EntitySourceFiles.MANIFEST), new byte[] { (byte) 0xc3, 0x28 });
		final var error = assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertTrue(error.getMessage().contains(EntitySourceFiles.MANIFEST));
		assertTrue(error.getMessage().contains("restore a valid UTF-8 manifest"));
		assertFalse(Files.exists(output("A.java")));
	}

	@Test
	void preservesEmptyAndWhitespaceQualifiersInManifestIdentities() throws Exception {
		final var identity = new TableIdentity("", " ", "A");
		final var source = new SourceUnit(identity, new TableIdentity(null, null, "A"), "A", "A.java", "a", List.of());
		final var result = new EntityGenerationResult(List.of(source), List.of(), HASH);
		new EntitySourceFiles(output(""), result, HASH, HASH, List.of()).publish(path -> { });
		final var rerun = new EntitySourceFiles(output(""), result, HASH, HASH, List.of());
		assertEquals(EntitySourceFiles.Kind.UNCHANGED, rerun.actions().getFirst().kind());
		rerun.publish(path -> { });
	}

	@Test
	void rejectsDirectoryTargetsAndInputOverlapBeforeWriting() throws Exception {
		Files.createDirectories(output("A.java"));
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		final var result = new EntityGenerationResult(List.of(), List.of(), HASH);
		assertThrows(CommandException.class, () -> new EntitySourceFiles(output(""), result, HASH, HASH,
				List.of(output("schema.xml"))));
		assertThrows(CommandException.class, () -> new EntitySourceFiles(output(""), result, HASH, HASH,
				List.of(directory)));
		assertFalse(Files.exists(output(EntitySourceFiles.MANIFEST)));
	}

	@Test
	void ignoresOrphanTemporaryFiles() throws Exception {
		Files.createDirectories(output(""));
		Files.writeString(output(".sqlapp-entities-orphan.tmp"), "left by a hard stop");
		publish(Map.of("A.java", "a"));
		assertEquals("left by a hard stop", Files.readString(output(".sqlapp-entities-orphan.tmp")));
	}

	@Test
	void rejectsSymlinkOrJunctionEscapesInDesiredAndManagedPaths() throws Exception {
		final Path outside = Files.createDirectories(directory.resolve("outside"));
		Files.createDirectories(output(""));
		link(output("linked"), outside);
		assertThrows(CommandException.class, () -> plan(Map.of("linked/A.java", "a")));
		assertFalse(Files.exists(outside.resolve("A.java")));
		publish(Map.of("A.java", "a"));
		final Path manifest = output(EntitySourceFiles.MANIFEST);
		Files.writeString(manifest, Files.readString(manifest).replace("A.java", "linked/A.java"));
		assertThrows(CommandException.class, () -> plan(Map.of("A.java", "a")));
		assertEquals("a", Files.readString(output("A.java")));
	}

	@Test
	void revalidatesJunctionTargetsBeforePublication() throws Exception {
		Files.createDirectories(output("nested"));
		final EntitySourceFiles files = plan(Map.of("nested/A.java", "a"));
		Files.delete(output("nested"));
		final Path outside = Files.createDirectories(directory.resolve("outside"));
		link(output("nested"), outside);
		assertThrows(CommandException.class, () -> files.publish(path -> { }));
		assertFalse(Files.exists(outside.resolve("A.java")));
	}

	private static void link(final Path link, final Path target) throws Exception {
		if (System.getProperty("os.name").startsWith("Windows")) {
			final Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
					.redirectErrorStream(true).start();
			final String output = new String(process.getInputStream().readAllBytes());
			assertEquals(0, process.waitFor(), output);
		} else {
			Files.createSymbolicLink(link, target);
		}
	}
}
