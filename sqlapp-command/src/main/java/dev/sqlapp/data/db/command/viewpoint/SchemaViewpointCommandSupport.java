/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 */
package dev.sqlapp.data.db.command.viewpoint;

import java.io.File;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpointResolver;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpointResolver.Resolution;
import dev.sqlapp.data.db.command.exceptions.CommandException;

public class SchemaViewpointCommandSupport {

	public Resolution resolve(Catalog catalog, File viewpointsFile, String viewpointId) {
		if (viewpointsFile == null || !viewpointsFile.isFile()) {
			throw new CommandException("Schema viewpoints file does not exist: " + viewpointsFile);
		}
		try {
			return new SchemaViewpointResolver().resolve(catalog, new SchemaViewpointsIO().read(viewpointsFile),
					viewpointId);
		} catch (IllegalArgumentException e) {
			throw new CommandException("Invalid schema viewpoint selection: " + e.getMessage(), e);
		}
	}

	public void retainSelectedTables(Catalog catalog, Resolution resolution) {
		var selected = java.util.Collections
				.newSetFromMap(new java.util.IdentityHashMap<dev.sqlapp.data.schemas.Table, Boolean>());
		selected.addAll(resolution.tables());
		catalog.getSchemas().forEach(schema -> schema.getTables().removeIf(table -> !selected.contains(table)));
	}
}
