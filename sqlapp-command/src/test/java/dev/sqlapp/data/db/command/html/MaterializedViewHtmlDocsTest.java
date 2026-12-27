package dev.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.*;
import java.io.File;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.sqlapp.data.schemas.*;

class MaterializedViewHtmlDocsTest {
	@TempDir
	File directory;

	@Test
	void displaysEscapedMaterializedViewOwner() throws Exception {
		var catalog = new Catalog("db");
		var schema = new Schema("reports");
		catalog.getSchemas().add(schema);
		var view = new MaterializedView("totals").setOwnerName("<Reporting & Owners>");
		view.setStatement("SELECT 7 AS total");
		schema.getMaterializedViews().add(view);
		var log = new MaterializedViewLog("totals_log");
		log.setMasterTableName("totals");
		schema.getMaterializedViewLogs().add(log);
		var command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(directory);
		command.setMultiThread(false);
		command.run();
		String detail = Files
				.readString(directory.toPath().resolve("materializedviews/" + HtmlUtils.objectFullPath(view) + ".html"));
		assertTrue(detail.contains("&lt;Reporting &amp; Owners&gt;"), detail);
		assertFalse(detail.contains("<Reporting & Owners>"), detail);
		assertTrue(detail.contains("class=\"object-metadata\""), detail);
		assertTrue(detail.contains("../schemas/reports.html"), detail);
		assertTrue(Files.exists(directory.toPath().resolve("materializedviews.html")));
		assertTrue(Files.exists(directory.toPath().resolve("materializedviewlogs.html")));
		assertTrue(Files.exists(directory.toPath()
				.resolve("materializedviewlogs/" + HtmlUtils.objectFullPath(log) + ".html")));
		String menu = Files.readString(directory.toPath().resolve("materializedviews.html"));
		assertTrue(menu.contains("materializedviews/" + HtmlUtils.objectFullPath(view) + ".html"), menu);
		String header = detail.substring(detail.indexOf("<header class=\"object-hero\">"), detail.indexOf("</header>"));
		assertFalse(header.contains("</dd>"), header);
	}

	@Test
	void groupsTableIdentityAndSchemaMetadataWithEscapedDisplayNames() throws Exception {
		var catalog = new Catalog("db");
		var schema = new Schema("PUBLIC");
		schema.setDisplayName("<Sales & Orders>");
		catalog.getSchemas().add(schema);
		var table = new Table("ORDER_DETAILS");
		table.setDisplayName("Order <Detail>");
		table.setDisplayRemarks("Details & prices");
		schema.getTables().add(table);
		var command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(directory);
		command.setMultiThread(false);
		command.run();
		String detail = Files
				.readString(directory.toPath().resolve("tables/" + HtmlUtils.objectFullPath(table) + ".html"));
		String header = detail.substring(detail.indexOf("<header class=\"object-hero\">"), detail.indexOf("</header>"));
		assertTrue(header.contains("<h1>Order &lt;Detail&gt;</h1>"), header);
		assertTrue(header.contains("class=\"object-display-name\">ORDER_DETAILS</div>"), header);
		assertTrue(header.contains("Details &amp; prices"), header);
		assertTrue(header.contains("href=\"../schemas/PUBLIC.html\">&lt;Sales &amp; Orders&gt;</a>"), header);
		assertTrue(header.indexOf("class=\"object-summary\"") < header.indexOf("<h1>"), header);
		assertTrue(header.indexOf("class=\"object-metadata\"") > header.indexOf("<h1>"), header);
		assertFalse(header.contains("</dd>"), header);
	}
}
