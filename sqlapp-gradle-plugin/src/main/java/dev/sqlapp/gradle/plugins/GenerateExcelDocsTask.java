/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.html.GenerateExcelDocsCommand;

/**
 * Generates an output-only Excel (.xlsx) schema documentation workbook from
 * Schema XML.
 */
@DisableCachingByDefault(because = "Workbook contains generation timestamp")
public abstract class GenerateExcelDocsTask extends AbstractTask<GenerateExcelDocsCommand> {

	public GenerateExcelDocsTask() {
		getOutputFile().convention(getProject().getLayout().getBuildDirectory().file("docs/sqlapp/schema-docs.xlsx"));
		getIncludeViews().convention(true);
		getIncludeDocumentationGaps().convention(true);
		getMaxRowsPerSheet().convention(100_000);
	}

	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getTargetFile();

	@OutputFile
	public abstract RegularFileProperty getOutputFile();

	@Input
	public abstract Property<Boolean> getIncludeViews();

	@Input
	public abstract Property<Boolean> getIncludeDocumentationGaps();

	@Input
	public abstract Property<Integer> getMaxRowsPerSheet();

	@Override
	protected GenerateExcelDocsCommand createCommand() {
		return new GenerateExcelDocsCommand();
	}

	@Override
	protected void beforeRun(final GenerateExcelDocsCommand command) {
		command.setTargetFile(getTargetFile().get().getAsFile());
		command.setOutputFile(getOutputFile().get().getAsFile());
		command.setIncludeViews(getIncludeViews().get());
		command.setIncludeDocumentationGaps(getIncludeDocumentationGaps().get());
		command.setMaxRowsPerSheet(getMaxRowsPerSheet().get());
	}
}
