# 移行 TODO {#migration-todo}

更新日: 2026-12-27。

完了済みの項目、検証記録および見送り判断は
[Migration TODO history](TODO-history.md) へ移動しました。

## 1.0前の未完了項目 {#pre-10-open-items}

- [ ] `Converters.getDefault()`(呼び出し175箇所)を不変にし、静的な
  `DefaultSqlExecutor.setInstance` を置き換える。横断的な設定機構と
  合わせて対応する(メンテナは横断的カスタマイズを意図的にサポートしている)。
- [ ] 可変な静的状態: `MvelUtils`、`CommandDefaultUtils`、`HtmlUtils.setLocale`
  (`Converters.getDefault()` と同様、横断的な設定機構と合わせて変更する)。
- [ ] `TextMapIterable` の Jackson 非依存形式を設計する(現在の公開コンストラクタは
  Jackson の `ObjectReader` を受け取っている)。
- [ ] `SchemaUtils.readXml(String)`(クラスパスリソース、ファイル、URL。テストから約800箇所の呼び出し)の扱いを決める。
- [ ] メンテナと真偽値プロパティの命名規則を確認する: `null` を許容する3値には
  `Boolean getX`(`getReadOnly`、`getStable`)、2値には `boolean isX`
  (`isCompression`、`isUnlogged`)を使う方針。
- [ ] `AbstractCommand.initializeContext()` で、すべての環境変数を MVEL や
  SQL テンプレートから引き続き参照可能にするかを判断する。
- [ ] ビルドスクリプトで `jsonConverter`、`yamlConverter`、`tomlConverter` や
  `converters.put(...)` を明示的にカスタマイズした場合の Gradle Configuration Cache を検証する。

## パーティション保守 {#partition-maintenance}

[パーティション保守ガイド](../gradle-plugin/partition-maintenance.md) と
[完了済みのパーティション保守履歴](TODO-history.md#partition-maintenance) を参照してください。

- [ ] PostgreSQL 派生データベースにおけるパーティション保守の実機検証:
  Aurora PostgreSQL (14–17)、AlloyDB (15–17)、EDB Postgres Advanced Server
  (14–18) は各 Dialect の `supportsPartitionMaintenance()` で有効化済み。
  AlloyDB Omni 15 (`15.17.0`)、16 (`16.8.0`)、17 (`17.9.0`) は 2026-12-27 に
  Docker で検証済み(`AlloyDBOmniPartitionMaintenanceDockerTest`: 作成、デフォルトパーティションの行移動、
  `DETACH` / `DETACH CONCURRENTLY` / `FINALIZE`、`ARCHIVE`、`DROP`)。
  マネージドの Google Cloud AlloyDB、AWS Aurora PostgreSQL、EDB Postgres Advanced Server は
  実環境が利用できるまで未検証(実験的扱い)。CockroachDB は `PARTITION OF` を持たないため非対応。
- 未検証(メンテナ容認済み): 適用中の TCP 障害・フェイルオーバー(JDBC 境界での障害注入のみ実施)と
  OS クロック変更。詳細な適用ケースは PostgreSQL 18.4 のみで実行。

## Access の複合列 {#access-complex-columns}

- [ ] Access の複合列(添付ファイル、複数値、バージョン履歴)を子テーブルに展開する。
  改名時の挙動を確認するための Microsoft Access サンプルファイル待ち。
  [Access の複合列](access-complex-columns.md) を参照してください。

## sqlapp-jdbc {#sqlapp-jdbc}

[sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md) および
[完了済みの sqlapp-jdbc フォローアップ](TODO-history.md#sqlapp-jdbc) を参照してください。

- [ ] `TsvParser` は既定で `#` 始まりの行をスキップし、値の前後の空白を除去する。
  `ImportDataCommand` でも変更すべきか判断する。
- [ ] 仕様書からの延期機能: Schema からの Java エンティティ生成、任意の複数親オブジェクトグラフ。
