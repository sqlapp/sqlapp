/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.swing.project.SqlappProject;

/** An open design for tests of other screens. */
public final class DesignerDriver {
	private final DesignerDocument document;

	public DesignerDriver(final Path file, final SqlappProject project) throws Exception {
		document = DesignerDocument.open(file, project, DiagramModel.Options.DEFAULT, () -> false);
	}

	private Table table(final String name) {
		return document.editor().tables().stream().filter(table -> table.getName().equals(name)).findFirst()
				.orElseThrow();
	}

	public void renameTable(final String from, final String to) {
		document.editor().renameTable(table(from), to);
	}

	public void renameColumn(final String table, final String from, final String to) {
		document.editor().renameColumn(table(table).getColumns().get(from), to);
	}

	public void save() throws Exception {
		document.saveSchema(document.file(), document.content());
		document.saveRenames(document.renames().declarations());
	}

	/** Follows a new baseline and removes the finished renames. */
	public void baselineChanged() throws Exception {
		if (!document.isBaselineChanged())
			throw new IllegalStateException("The baseline is the same.");
		document.refreshBaseline();
		if (document.baselineProblem() != null || !document.renameQuestions().isEmpty())
			throw new IllegalStateException(document.baselineProblem() + document.renameQuestions());
		document.removeRenameEntries(
				document.renameEntries().stream().filter(DesignerRenames.Entry::done).toList());
		document.saveRenames(document.renames().declarations());
	}

	public String renames() throws Exception {
		return Files.readString(DesignerDocument.renamesFile(document.file()));
	}

	public List<String> problems() {
		return document.problems();
	}
}
