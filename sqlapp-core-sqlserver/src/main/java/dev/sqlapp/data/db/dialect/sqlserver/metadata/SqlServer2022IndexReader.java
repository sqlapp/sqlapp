/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SqlServer2022のインデックス読み込みクラス。順序付きクラスタ化列ストアインデックスのORDER列を読み込みます。
 */
public class SqlServer2022IndexReader extends SqlServer2019IndexReader {

	public SqlServer2022IndexReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("indexes2022.sql");
	}
}
