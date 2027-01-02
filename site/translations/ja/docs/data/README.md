# データ処理 {#data-processing}

[ドキュメント一覧](../README.md)

| 目的 | ガイド |
|---|---|
| Excelのルールから大量のテストデータを生成する | [テストデータ生成](test-data-generation.md) |
| 言語と地域を選んで氏名・住所・メールアドレス・カード番号を生成する | [現実的なテストデータ](realistic-test-data.md) |
| データベーステストの前に行を投入し、後でテーブルを比較する | [テストデータと期待データ](database-tests.md) |
| テストデータ生成のYAML・MVELルールを記述・検証する | [テストデータ生成 YAML・MVEL リファレンス](generator-reference.md) |
| 生成データセットの再現性と検証を確認する | [ジェネレーターの検証と再現性](generator-reproducibility.md) |
| JavaとJDBCの値を変換する | [値のコンバーター](converters.md) |
| 各DialectのSQL INTERVAL値を扱う | [INTERVAL値](interval-values.md) |
| CSV・TSV・固定バイト長レコードを読み書きする | [テキストファイル入出力](text-file-io.md) |
| ローカルのApache Parquetファイルを読み書きする | [Parquet入出力](parquet.md) |
| Schemaのテーブル行を挿入・更新挿入する | [バルク挿入・UPSERT](bulk-insert.md) |
| バルクトランザクションやバッチ失敗から復旧する | [バルクトランザクション復旧](bulk-transaction-recovery.md) |
| JDBC SQLテンプレートとバッチ更新を実行する | [JDBC SQLテンプレート](jdbc-sql.md) |
| SQLの結果をレコードに読み込み、件数取得やストリーミングを行う（試験的） | [sqlapp-jdbc SQLクライアント](sqlapp-jdbc.md) |
| `sqlapp-jdbc` とMyBatisの違いを詳しく比較する（バッチ・親子ツリー・2-way SQL） | [MyBatisの課題と sqlapp-jdbc の優位点](sqlapp-jdbc-vs-mybatis.md) |
| 関連する行を階層として処理する | [JDBCツリーデータセッション](jdbc-tree-data-session.md) |
| 階層型のCOBOL処理をJavaに移す | [COBOL移行例](jdbc-tree-data-cobol-migration-example.md) |
| Gradleで保存済みデータを出力・変換する | [カスタムタスク](../gradle-plugin/custom-tasks-and-migrations.md) |
| データベースごとに生成されるMERGE・UPSERT文を確認する | [MERGE SQL](merge-sql.md) |
| MySQLのMERGE（`ON DUPLICATE KEY UPDATE`）SQLを生成する | [MySQL MERGE](../../sqlapp-core-mysql/docs/merge.md) |
| MySQLのTEXT型の容量を確認する | [MySQL TEXT型](../../sqlapp-core-mysql/docs/text-types.md) |
| MySQLのDATETIMEとTIMESTAMPの精度をマッピングする | [MySQL TIMESTAMP](../../sqlapp-core-mysql/docs/timestamp.md) |
| MySQLの `TINYINT(1)` の真偽値と数値の扱いを調整する | [MySQL TINYINT](../../sqlapp-core-mysql/docs/tinyint.md) |

再開可能な転送、移行ジョブ、検証、修復、スナップショットは[データ転送と移行](../migration/README.md)を参照してください。
JDBCツリー処理の実エンジンでの検証根拠は[検証ガイド](../development/jdbc-tree-data-real-db-verification.md)にあります。
