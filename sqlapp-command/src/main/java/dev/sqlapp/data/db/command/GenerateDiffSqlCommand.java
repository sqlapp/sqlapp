/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command;

import java.io.File;
import java.util.List;

import dev.sqlapp.data.db.command.properties.EqualsHandlerProperty;
import dev.sqlapp.data.db.command.properties.SchemaOptionsProperty;
import dev.sqlapp.data.db.command.properties.SqlFactoryRegistryProperty;
import dev.sqlapp.data.db.sql.Options;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.TableRenameSql;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DbObjectCollection;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DbObjectDifferenceCollection;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.TableRenames;
import dev.sqlapp.util.CommonUtils;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * 差分Operation生成コマンド
 * 
 * @author tatsuo satoh
 *
 */
@Getter
@Setter
public class GenerateDiffSqlCommand extends AbstractSqlGenerateCommand
		implements SchemaOptionsProperty, EqualsHandlerProperty, SqlFactoryRegistryProperty {
	/**
	 * Output originalFilePath
	 */
	private DbCommonObject<?> original;
	/**
	 * Output targetFilePath
	 */
	private DbCommonObject<?> target;

	private EqualsHandler equalsHandler = new DefaultSchemaEqualsHandler();

	private SqlFactoryRegistry sqlFactoryRegistry;

	private List<SqlOperation> sqlOperations = CommonUtils.list();;

	private Options schemaOptions = new Options();

	/**
	 * NONE, INFER or EXPLICIT; {@code null} keeps the mode of the equals handler.
	 */
	private RenameDetection renameDetection;

	/**
	 * Table and column rename declarations (YAML), used with EXPLICIT; {@code null} keeps the
	 * declarations of the equals handler.
	 */
	private File renamesFile;

	/** True after an odd number of {@link #swap()} calls. */
	@Setter(AccessLevel.NONE)
	private boolean swapped;

	/** Tables renamed in the last run and warnings, or {@code null} before a run. */
	@Setter(AccessLevel.NONE)
	private TableRenames tableRenames;

	/** Result of checking the column declarations in the last run. */
	@Setter(AccessLevel.NONE)
	private ColumnRenameDeclarations.Check columnRenameCheck = ColumnRenameDeclarations.Check.EMPTY;

	@SuppressWarnings({ "rawtypes", "unchecked" })
	@Override
	protected void doRun() {
		sqlOperations = CommonUtils.list();
		tableRenames = applyRenames();
		final EqualsHandler equalsHandler = tableRenames.equalsHandler();
		if (this.getTarget() instanceof DbObject) {
			final DbObject original = (DbObject) tableRenames.before();
			final DbObject target = (DbObject) this.getTarget();
			final DbObjectDifference difference = original.diff(target, equalsHandler);
			final SqlFactoryRegistry sqlFactoryRegistry = getSqlFactoryRegistry(target);
			if (this.getSchemaOptions() != null) {
				sqlFactoryRegistry.setOptions(this.getSchemaOptions());
			}
			sqlOperations.addAll(TableRenameSql.create(sqlFactoryRegistry, tableRenames));
			final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
			sqlOperations.addAll(sqlFactory.createDiffSql(difference));
		} else {
			final DbObjectCollection original = (DbObjectCollection) tableRenames.before();
			final DbObjectCollection target = (DbObjectCollection) this.getTarget();
			final DbObjectDifferenceCollection differences = original.diff(target, equalsHandler);
			final SqlFactoryRegistry sqlFactoryRegistry = getSqlFactoryRegistry(target);
			if (this.getSchemaOptions() != null) {
				sqlFactoryRegistry.setOptions(this.getSchemaOptions());
			}
			sqlOperations.addAll(TableRenameSql.create(sqlFactoryRegistry, tableRenames));
			for (final DbObjectDifference difference : differences.getList(State.Deleted)) {
				final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
				sqlOperations.addAll(sqlFactory.createDiffSql(difference));
			}
			for (final DbObjectDifference difference : differences.getList(State.Added, State.Modified)) {
				final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
				sqlOperations.addAll(sqlFactory.createDiffSql(difference));
			}
		}
	}

	/**
	 * Applies the rename settings and the declared table renames. After
	 * {@link #swap()} the declarations are reversed, so that version-down SQL renames
	 * the tables and columns back.
	 */
	private TableRenames applyRenames() {
		EqualsHandler handler = RenamesFile.apply(getEqualsHandler(), renameDetection, renamesFile);
		if (swapped) {
			handler.setTableRenameDeclarations(handler.getTableRenameDeclarations().reversed());
			handler.setColumnRenameDeclarations(handler.getColumnRenameDeclarations().reversed());
		}
		final TableRenames renames = TableRenames.apply(this.getOriginal(), this.getTarget(), handler);
		for (final TableRenames.Warning warning : renames.warnings()) {
			this.warn(warning.code() + ": " + warning.message());
		}
		columnRenameCheck = renames.equalsHandler().getColumnRenameDeclarations().check(renames.before(),
				this.getTarget());
		for (final ColumnRenameDeclarations.Warning warning : columnRenameCheck.warnings()) {
			this.warn(warning.code() + ": " + warning.message());
		}
		return renames;
	}

	private SqlFactory<?> getSqlFactory(final SqlFactoryRegistry sqlFactoryRegistry,
			final DbObjectDifference difference) {
		return sqlFactoryRegistry.getSqlFactory(difference);
	}

	/**
	 * swap original and target
	 */
	public void swap() {
		final DbCommonObject<?> original = this.original;
		final DbCommonObject<?> target = this.target;
		this.original = target;
		this.target = original;
		this.swapped = !this.swapped;
	}

}
