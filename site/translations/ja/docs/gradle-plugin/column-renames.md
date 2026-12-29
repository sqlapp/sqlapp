# 列の rename の宣言 {#column-rename-declarations}

スキーマ差分は、既定では列の rename を推測しません。列の名前がなくなり新しい名前が
現れると、差分は DROP と ADD として報告し、`generateDiffSql` は古い値を捨てます。
値を残すには、rename を YAML ファイルで宣言し、`renameDetection` を
`EXPLICIT` にします。宣言した組だけが rename になり、それ以外の新しい名前は
これまでどおり DROP と ADD です。

| `renameDetection` | rename になる列 |
|---|---|
| `NONE`（既定） | なし。新しい名前は DROP と ADD |
| `INFER` | 同じ位置で1列が消え1列が加わった組。同じ箇所に2つ以上の変更があれば曖昧としてエラー |
| `EXPLICIT` | `renamesFile` に宣言した組だけ。列の位置は問わない |

`EXPLICIT` と `INFER` は併用できません。`NONE` や `INFER` のまま宣言を渡すと
エラーになります。意図した rename が黙って DROP と ADD になるのを防ぐためです。

## 宣言ファイル {#declaration-file}

```yaml
formatVersion: 1
columns:
  - table:
      catalog: null
      schema: PUBLIC
      name: CUSTOMERS
    from: FAX_NUMBER
    to: FAX
    note: Shortened while the fax screen was redesigned
```

- `table` は部分ごとに完全一致で比較します。`null` や省略は「未設定」を意味し、
  その部分のないテーブルにだけ一致します。「何でもよい」にはなりません。
  Schema XML に記録されている名前、たとえば `exportSchemaXml` で出力したファイルの
  catalog を書いてください。
- `from` と `to` は大文字小文字や空白を含めて完全一致で比較します。引用が必要な
  名前やドットを含む名前も、そのまま書きます。
- `note` は任意で、DDL リスク診断のレポートに転記されます。
- 未知のキーはエラーです。
- `tables:` では[テーブルの rename](#table-renames)を宣言します。

## テーブルの rename {#table-renames}

差分はテーブルを名前で対応付けます。そのため名前を変えたテーブルは DROP と CREATE に
なり、行はすべて失われます。同じファイルの `tables:` で宣言してください。

```yaml
formatVersion: 1
tables:
  - schema: PUBLIC
    from: CUSTOMER
    to: CUSTOMERS
columns:
  - table: {schema: PUBLIC, name: CUSTOMER}
    from: FAX_NUMBER
    to: FAX
```

- `catalog`、`schema`、`note` は任意で、意味は列の場合と同じです。別のスキーマへの
  移動はできません。
- 列の rename では、テーブルを古い名前と新しい名前のどちらで書いてもかまいません。
- テーブルの rename は推測しません。`INFER` でも同じです。
- `generateDiffSql` は先にテーブルの名前を変え、その後でほかの変更を出力します。ほかの
  テーブルの外部キーは rename に追従し、作り直しません。
- `diffSchemaXml` は名前を変えたテーブルをログに出力します。`diagnoseDdlRisk` はそれぞれを
  `RENAME_TABLE` の変更として、`renameSource` を `DECLARED` にして報告します。
- `synchronizeSchema`、`generateJavaSchema`、`rehearseDdl` はテーブルの rename に対応して
  いません。前の2つは、ファイルに `tables:` の宣言があるとエラーで停止します。

SQL を生成するのは次のデータベースです。それ以外のデータベースでは `generateDiffSql` が
エラーで停止し、代わりにテーブルを削除することはありません。

| データベース | 確認した内容 |
|---|---|
| H2、HSQLDB、SQLite、DuckDB | データベースで実行し、行が残ることを確認 |
| PostgreSQL、MySQL、MariaDB、Oracle、SQL Server（2005 以降）と、同じ SQL を使う Aurora、AlloyDB、EDB | SQL の文字列だけを確認。サーバーでは実行していない |

SQL を実行する前に、次の点を確認してください。

- ビュー、ルーチン、トリガー、アプリケーションの SQL に書かれた古い名前は変わりません。
- 変更後のスキーマに古いテーブル名を指すシノニムが残っていれば、警告
  `RENAME_SYNONYM` を出します。
- DuckDB は、索引があるテーブルと、外部キーで参照されているテーブルの rename を拒否します。
- 古いテーブル名を含む索引名や制約名は、そのまま残ります。

## 宣言の検査 {#how-declarations-are-checked}

宣言はそれぞれ、変更前と変更後のスキーマと照合します。規則はテーブルでも同じです。

| 状態 | 結果 |
|---|---|
| `from` が変更前だけにあり、`to` が変更後だけにある | rename になる。型など同じ列のほかの変更も同じ変更に含める |
| `from` がなく、`to` が両方にある | 警告 `RENAME_ALREADY_APPLIED`。宣言を削除する |
| テーブル、または両方の列が見つからない | 警告 `RENAME_UNUSED`。名前を確認する |
| `from` が変更後にも残っている、または `to` が変更前にもある | エラー |
| `from` が消えたのに、変更後のテーブルに `to` がない | エラー。rename が DROP になってしまうため |
| テーブルの同じ `from` または同じ `to` に宣言が2つある | エラー |
| `A -> B` と `B -> C` のような連鎖、`A -> B` と `B -> A` のような入れ替え | エラー。最終的な名前だけを宣言するか、入れ替えは一時的な名前を使って別の変更に分ける |

警告は生成 SQL を変えません。変更の適用後に宣言ファイルが残っているのはよくある
ことだからです。`diagnoseDdlRisk` はこれらを設定の診断
`CONFIG_RENAME_ALREADY_APPLIED` と `CONFIG_RENAME_UNUSED` として報告するので、
`failOnSeverity: WARNING` のポリシーではこれらで失敗します。ほかのタスクはログに
出力します。

## 設定 {#settings}

生成 SQL と診断する変更が同じになるよう、スキーマを比較するすべてのタスクに同じ
モードとファイルを設定してください。

```groovy
generateDiffSql {
    renameDetection = "EXPLICIT"
    renamesFile = file("schema/renames.yaml")
}
diffSchemaXml {
    renameDetection = "EXPLICIT"
    renamesFile = file("schema/renames.yaml")
}
diagnoseDdlRisk {
    renameDetection = "EXPLICIT"
    renamesFile = file("schema/renames.yaml")
}
```

`diagnoseDdlRisk` の設定ファイルでは `renameDetection` と `renamesFile`
のキーを使います。相対パスは設定ファイルの場所を基準に解決します。DDL リスク診断の
レポートは、宣言ファイルを SHA-256 とともに `inputs` に記録し、rename した列を
それぞれ `RENAME_COLUMN` の変更として、`renameSource` を `DECLARED`
（`INFER` では `INFERRED`）にして記録します。宣言した rename では `DDL002` を
出しません。同じ列の型や NOT NULL の変更は、引き続き `DDL003` と `DDL004` で
検査します。

`withVersionDown` を使うと、`generateDiffSql` はバージョンダウン用の SQL に宣言を
逆向きに適用し、列の名前を元に戻します。

## スキーマの同期 {#schema-synchronization}

`synchronizeSchema` はデータベースと Schema XML を比べます。そのため、変更前の
スキーマはデータベースです。設定は同じ2つです。

```groovy
synchronizeSchema {
    renameDetection = "EXPLICIT"
    renamesFile = file("schema/renames.yaml")
}
```

- `table` には、データベースが返す名前を書きます。たとえば、同じデータベースから
  `exportSchemaXml` で出力したときに記録されるカタログ名とスキーマ名です。
- 宣言は、SQL を流す前に、その実行のすべてのオブジェクトに対してまとめて検査
  します。エラーがあれば、データベースを変えずにタスクが失敗します。警告はログに
  出します。
- rename を流した後の実行では、その宣言は `RENAME_ALREADY_APPLIED` になります。
  これで SQL は変わらないので、同じファイルは消すまで置いたままにできます。

## Java API {#java-api}

```java
EqualsHandler handler = new DefaultSchemaEqualsHandler()
        .setRenameDetection(RenameDetection.EXPLICIT)
        .setColumnRenameDeclarations(ColumnRenameDeclarations.of(List.of(
                new ColumnRenameDeclaration(null, "PUBLIC", "CUSTOMERS", "FAX_NUMBER", "FAX", null))));
ColumnRenameDeclarations.Check check = handler.getColumnRenameDeclarations().check(before, after);
DbObjectDifference difference = before.diff(after, handler);
```

`check` は適用される宣言と警告を返し、エラーのときは
`RenameDeclarationException` を投げます。差分自体も、テーブルと矛盾する
宣言を拒否します。YAML ファイルは `sqlapp-command` の
`RenamesFile.read(file)` で読みます。

テーブルの rename は、差分の前に行う別の手順です。テーブルの rename が残ったハンドラーで
差分を取るとエラーになります。`apply` が変更するのはコピーで、`before` は変わりません。

```java
EqualsHandler handler = new DefaultSchemaEqualsHandler()
        .setRenameDetection(RenameDetection.EXPLICIT)
        .setTableRenameDeclarations(TableRenameDeclarations.of(List.of(
                new TableRenameDeclaration(null, "PUBLIC", "CUSTOMER", "CUSTOMERS", null))));
TableRenames renames = TableRenames.apply(before, after, handler);
List<SqlOperation> sql = TableRenameSql.create(registry, renames);
DbObjectDifference rest = ((Schema) renames.before()).diff(after, renames.equalsHandler());
```
