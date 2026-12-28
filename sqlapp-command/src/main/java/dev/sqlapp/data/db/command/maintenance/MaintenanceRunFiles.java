package dev.sqlapp.data.db.command.maintenance;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The directory of one apply run, shared by every kind of the run:
 *
 * <pre>
 * &lt;runs&gt;/&lt;UTC start&gt;-&lt;run id&gt;/run.json
 * &lt;runs&gt;/&lt;UTC start&gt;-&lt;run id&gt;/&lt;record of a table&gt;.json
 * </pre>
 *
 * The first kind that starts creates the directory; an existing one is never
 * written. {@code run.json} holds the run, the database identity and
 * {@code status}: {@code STARTED}, then {@code FINISHED} when the apply ends.
 * Each kind adds its results to it. Each file is written to a temporary file,
 * forced to the device and moved over the old one in one step. The records hold
 * no password or connection URL.
 */
public class MaintenanceRunFiles {

	public static final int RUN_FORMAT_VERSION = 1;

	private static final DateTimeFormatter DIRECTORY_TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
			.withZone(ZoneOffset.UTC);

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private final Path runsDirectory;

	private Path runDirectory;

	private final Map<String, Object> run = new LinkedHashMap<>();

	public MaintenanceRunFiles(Path runsDirectory) {
		this.runsDirectory = runsDirectory;
	}

	/** @return the directory that holds the run directories */
	public Path getRunsDirectory() {
		return runsDirectory;
	}

	/** @return directory of the run, or {@code null} before the run starts */
	public Path getRunDirectory() {
		return runDirectory;
	}

	/** @return {@code true} once the directory of the run exists */
	public boolean isStarted() {
		return runDirectory != null;
	}

	/**
	 * Creates the directory of the run and writes {@code run.json}, once; a later
	 * kind of the same apply uses the same directory.
	 */
	public void start(MaintenanceRun maintenanceRun) throws IOException {
		if (runDirectory != null) {
			return;
		}
		Files.createDirectories(runsDirectory);
		Path directory = runsDirectory
				.resolve(DIRECTORY_TIME.format(maintenanceRun.startedAt()) + "-" + maintenanceRun.runId());
		Files.createDirectory(directory);
		// the new directory itself is an entry of the runs directory
		forceDirectory(runsDirectory);
		this.runDirectory = directory;
		run.putAll(runMap(maintenanceRun));
		run.put("status", "STARTED");
		write("run.json", run);
	}

	/** Adds entries to {@code run.json} and writes it again. */
	public void updateRun(Map<String, Object> entries) throws IOException {
		run.putAll(entries);
		write("run.json", run);
	}

	/** Writes {@code run.json} with {@code status: FINISHED}. */
	public void finish(boolean successful) throws IOException {
		run.put("status", "FINISHED");
		run.put("successful", successful);
		write("run.json", run);
	}

	/** @return a shallow copy of the current {@code run.json} contents */
	public Map<String, Object> runSnapshot() {
		return new LinkedHashMap<>(run);
	}

	/** The run, its start and the database, as {@code run.json} holds them. */
	public static Map<String, Object> runMap(MaintenanceRun run) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("formatVersion", RUN_FORMAT_VERSION);
		map.put("runId", run.runId());
		map.put("startedAt", run.startedAt().toString());
		map.put("baseTime", run.baseTime().toString());
		DatabaseIdentity identity = run.identity();
		Map<String, Object> database = new LinkedHashMap<>();
		database.put("systemIdentifier", identity.systemIdentifier());
		database.put("databaseId", identity.databaseId());
		database.put("databaseName", identity.databaseName());
		map.put("database", database);
		return map;
	}

	/**
	 * Reads and validates {@code run.json}. A missing {@code formatVersion} is
	 * accepted as version {@value #RUN_FORMAT_VERSION}; a non-integer or unknown
	 * version is rejected.
	 */
	static JsonNode readRunJson(Path runFile) throws IOException {
		final JsonNode root;
		try {
			root = MAPPER.readTree(Files.readString(runFile, StandardCharsets.UTF_8));
		} catch (JacksonException e) {
			throw new IOException(e.getMessage(), e);
		}
		if (root == null || !root.isObject()) {
			throw new IOException("run.json must be a JSON object");
		}
		final JsonNode version = root.get("formatVersion");
		if (version != null && !version.isNull()) {
			if (!version.isIntegralNumber() || !version.canConvertToInt()) {
				throw new IOException("formatVersion must be an integer: " + version);
			}
			if (version.asInt() != RUN_FORMAT_VERSION) {
				throw new IOException(
						"unsupported formatVersion: " + version.asInt() + " (expected " + RUN_FORMAT_VERSION + ")");
			}
		}
		return root;
	}

	/** Writes one file of the run in one step. */
	public void write(String name, Map<String, Object> map) throws IOException {
		writeText(name, MAPPER.writeValueAsString(map));
	}

	/** Writes one UTF-8 text file of the run in one step. */
	public void writeText(String name, String text) throws IOException {
		if (runDirectory == null) {
			throw new IOException("The run has not started");
		}
		Path target = runDirectory.resolve(name);
		Path temporary = Files.createTempFile(runDirectory, name, ".tmp");
		try {
			Files.writeString(temporary, text, StandardCharsets.UTF_8);
			// a start record is written before the change: it must survive a crash of
			// the machine
			try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
				channel.force(true);
			}
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				throw new IOException("The record cannot be replaced in one step: " + target, e);
			}
			forceDirectory(runDirectory);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/**
	 * Writes a JSON document to an arbitrary file path, creating parent
	 * directories as needed and replacing any existing file via a temporary file.
	 */
	public static void writeJsonAtomically(Path target, Map<String, Object> map) throws IOException {
		Path absolute = target.toAbsolutePath().normalize();
		Path parent = absolute.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temporary = Files.createTempFile(parent != null ? parent : Path.of("."), absolute.getFileName().toString(),
				".tmp");
		try {
			Files.writeString(temporary, MAPPER.writeValueAsString(map), StandardCharsets.UTF_8);
			try {
				Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/**
	 * Writes the entries of a directory, such as a renamed record, to the device.
	 * Windows cannot open a directory for this; NTFS keeps the rename in its
	 * journal, so the step is left out there.
	 */
	public static void forceDirectory(Path directory) throws IOException {
		if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows")) {
			return;
		}
		try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
			channel.force(true);
		}
	}
}
