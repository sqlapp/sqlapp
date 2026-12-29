# マイグレーションを再生して Schema XML を作る

[ドキュメント索引](../README.md) · [タスクリファレンス](task-reference.md)

`replayMigrations` は空の使い捨て DB でマイグレーション SQL を実行し、変更前の Schema XML を作ります。出力を `generateDiffSql` に渡します。既存の XML だけのワークフローは引き続き DB 不要です。初期の SQL が削除された履歴には、baseline XML から開始時の構造を作成できます。

## 設定 {#configuration}

```groovy
migration {
    sqlDirectory = file('src/main/resources/sql')
}
tasks.named('replayMigrations') {
    replayEnabled = true
    outputFile = layout.buildDirectory.file('schema/before.xml')
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_REPLAY_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_REPLAY_USER')
        password = providers.environmentVariable('SQLAPP_REPLAY_PASSWORD')
    }
}
tasks.named('generateDiffSql') {
    originalFile = tasks.named('replayMigrations').flatMap { it.outputFile }
    targetFile = file('schema/target.xml')
}
```

[はじめに](getting-started.md)に従い、タスクの実行時クラスパスに JDBC ドライバーと方言を用意してください。実行を有効にする前に SQL ファイルを確認します。再生用の接続はタスクに設定する必要があり、migration 拡張の接続先は継承しません。DB はこの実行専用の使い捨て環境にしてください。検証済みのサーバー版は後述します。[組み込み DB の実行例](../../examples/gradle/README.md#migration-replay)も参照してください。

## 設定項目と実行 {#settings-and-execution}

| プロパティ | 既定値と意味 |
|---|---|
| `dataSource` | 必須。タスク専用の接続先 |
| `replayEnabled` | `false`。実行と後片付けを明示的に許可 |
| `outputFile` | 必須。行と再生履歴を含まない UTF-8 Schema XML |
| `sqlDirectory` | migration から継承。実在するディレクトリが必要 |
| `setupSqlDirectory`, `finalizeSqlDirectory` | 継承。タスクで任意に上書き可能 |
| `recursive`, `encoding`, `repeatableMigrations` | 継承。コマンドの既定値は `false`, `UTF-8`, `false` |
| `rejectNonTransactional`, `lockTimeoutSeconds` | 継承。コマンドの既定値は `false` と未指定 |
| `fileDirectory`, `placeholders`, `placeholderPrefix`, `placeholderSuffix`, `parameters` | SQL 変換設定を継承。タスクで上書き可能 |
| `includeSchemas` | 空リストなら baseline があればそのスキーマ、なければ接続の現在スキーマを選択。名前は完全一致 |
| `target` | `schema`。複数の出力スキーマには `catalog` の明示指定が必要 |
| `keepObjects` | `false`。有効にすると調査用に作成物を保持 |
| `baselineSchemaFile`, `baselineVersion` | 任意の組：構造のみの開始 XML と、それが表す最後の版 |
| `baselineHistoryTableName` | baseline からの履歴除外専用。migration の履歴表名を継承し、未設定なら `changelog` |

版付き UP ファイル、設定で有効な repeatable、通常の setup/finalize フェーズを migration と同じ順序で実行します。`migration` と同じく、適用対象の SQL ファイルがなければ setup と finalize は実行しません。通常の実行系とトランザクション規則を使用し、非トランザクションファイルも同じ規則で扱います。常に最後のファイル版まで実行します。履歴表設定、版上限、履歴のみのモード、計画の承認、ドリフトの入力、実行レポートの出力先は継承しません。毎回再生し、Gradle の up-to-date 判定とビルドキャッシュの再利用は無効です。

SQL ディレクトリの未設定・不存在は変更前にエラーになります。実在していても baseline、版付き SQL、有効な repeatable がいずれもなければ警告します。必要な行はタスク専用の setup ディレクトリで準備できます。ロール・表領域などのサーバーオブジェクトは使い捨て環境に準備してください。SQL 失敗はエラーであり、スキップしません。現在のファイルから過去の repeatable の内容やデプロイ時の実行タイミングは復元できません。

## 範囲・出力・後片付け {#scope-output-and-cleanup}

選択したスキーマと専用の再生履歴を置く現在スキーマは、実行前に空または未作成である必要があります。拒否した場合は後片付けを実行しません。実行前後のスキーマ名を比較して、新規スキーマを失敗時にも検出します。検査範囲外で実行前から存在したスキーマは、出力も削除もしません。システムスキーマは見えているだけでは対象にしません。SQL を隔離する仕組みではないため、権限を制限し、範囲外の既存スキーマやサーバーオブジェクトを変更する SQL は書かないでください。

名前は DB が報告する表記に合わせてください。大小だけが違う名前しか見つからない場合、大小を区別しない製品でも、変更前にエラーにします。選択したスキーマは再生後に存在する必要があり、見つからなければ既存 XML を置換せずに失敗します。現在スキーマは dialect の reader から取得し、JDBC のスキーマ取得で値が返らない製品にも対応します。

スキーマ名・カタログ識別情報・XML ルート階層は target と合わせてください。MySQL/MariaDB のスキーマは DB そのものなので、使い捨て DB の名前が違うと不要なスキーマ DROP/CREATE 差分が出るおそれがあります。スキーマ名の置換は未対応です。
既定の出力は単一の Schema XML ルートです。再生で複数の出力スキーマができる場合は失敗し、カタログルートの明示指定を求めます。target のエクスポートもルートとスキーマ選択を合わせてください。主キーなどの制約名はマイグレーション SQL に明示してください。DB の自動命名は実行ごとに異なり、実際のメタデータ差分になる可能性があります。

現在スキーマ上の専用の版付き・repeatable 履歴表を使うため、最初のファイルでアプリケーションスキーマを作成できます。両表とそれらが所有する制約・索引は XML に含めません。target XML の出力でも本来の履歴表を除外してください。

```groovy
tasks.named('exportSchemaXml') {
    target = 'schema'
    includeSchemas.add('PUBLIC')
    dumpRows = false
    excludeObjects.addAll('changelog', 'changelog_repeatable')
}
```

除外名は実際に設定した履歴表名に合わせます。target にだけ履歴表があると、不要な CREATE SQL が生成される可能性があります。

複数スキーマでは、target の出力からカタログレベルのロール・ユーザー・メンバーシップ・権限・設定も除きます。再生 XML は選択したスキーマの構造だけを含み、これらのサーバーオブジェクトは含みません。次の HSQLDB 用の例は [replay-catalog.gradle](../../examples/gradle/replay-catalog.gradle) としても管理し、実際の Gradle タスクを通して双方向とも生成 SQL が0件になることをテストしています。エクスポートの接続は別途設定し、スキーマ名と履歴名を実際の名前に合わせてください。アプリケーションスキーマだけを選ぶことでシステムスキーマを除外します。表名だけの除外ではサーバーオブジェクトは除けません。

```groovy
// Configure the export connection separately for your target database.
tasks.named('replayMigrations') {
    target = 'catalog'
}
tasks.named('exportSchemaXml') {
    target = 'catalog'
    includeSchemas.addAll('APP', 'PUBLIC')
    excludeObjects.addAll('changelog', 'changelog_repeatable')
    dumpRows = false
    converter = { object ->
        if (object.metaClass.respondsTo(object, 'getSchemas')) {
            [object.settings, object.roles, object.users, object.roleMembers,
             object.objectPrivileges, object.columnPrivileges, object.routinePrivileges,
             object.schemaPrivileges, object.userPrivileges, object.rolePrivileges].each { it.clear() }
        }
    } as java.util.function.Consumer
}
```

再生はエクスポートと同じくスキーマ reader の順序に従います。スキーマコレクションの差分もリスト上の位置ではなく名前で照合するため、順序だけではスキーマ DROP/CREATE を生成しません。スキーマ内の実際の差分は引き続き対象です。上記のカタログフィルターはインメモリ HSQLDB でのみ検証済みです。他製品の追加サーバーオブジェクトは別途確認してください。

再生またはメタデータ読取に失敗すると、既存 XML を保持してタスクを失敗させ、後続の差分生成を停止します。明示的に作成物を保持する場合を除き、成功時も失敗時も後片付けを試みます。検査した既存スキーマ自体は残し、新規スキーマは削除します。後片付けの失敗は警告とし、読取に成功した XML は出力できます。再実行前に残存物を調査して削除してください。コマンドの結果 getter から対象範囲・警告・後片付けの失敗・保持状態・migration の詳細を参照できます。

Java では `ReplayMigrationsCommand` に明示的な接続先、SQL ディレクトリ、出力ファイル、実行許可を設定し、`run()` を呼んで `getResult()` を確認します。

## baseline からの開始 {#starting-from-a-baseline}

SQL 履歴が空の DB から始まらない場合は、再生タスクに次の設定を追加します。

```groovy
tasks.named('replayMigrations') {
    baselineSchemaFile = layout.projectDirectory.file('schema/baseline.xml')
    baselineVersion = 5L
    // Optional override when the baseline uses a different history name:
    baselineHistoryTableName = 'APP.changelog'
}
```

両方の設定が必要です。同じ DB 製品の Schema または Catalog XML を使い、スキーマ名を明示してください。スキーマ名は置換しません。baseline のカタログ名と再生先の DB 名が異なる場合は両方の名前を警告に示し、接続先の再生カタログにオブジェクトを作成します。本番からの出力を名前の異なる使い捨て DB にそのまま使えます。変更前に baseline の全スキーマが空か確認します。スキーマを明示選択する場合は baseline の全スキーマを含め、複数ならカタログ出力を指定します。baseline カタログのサーバーオブジェクトと設定は警告して除外します。必要なロール・表領域などは別途準備してください。アプリケーションの行データは拒否します。行を含めずにエクスポートし、初期データはタスク専用の setup ディレクトリで用意します。除外される履歴表の行は許容します。

作成前に本来の履歴表と repeatable 用の表を除外します。baseline の履歴名は table または schema.table で指定します。スキーマを省略した名前の候補は最大一つでなければならず、曖昧な場合はスキーマ名を付けます。この名前は専用の実行履歴や接続先には影響しません。

接続先の方言の SQL ファクトリで baseline の構造を作成した後、baseline の版以下で存在するファイルを適用済みとして登録します。その SQL・フック・repeatable は実行しません。その後、通常の migration として setup、残りの版付きファイル、有効な repeatable、finalize を実行します。baseline の後に適用対象がなければ、setup と finalize は実行しません。古い SQL は削除されていても構いません。baseline が版5で版10だけがある場合は、版10だけを実行します。baseline があれば空の SQL ディレクトリも有効です。指定した境界が最後のファイル版より大きい場合は警告し、失敗にはしません。コマンドの `getBaselineAppliedVersions()` で、この段階で登録した版を最後の migration レポートと分けて参照できます。

[baseline の実行例](../../examples/gradle/README.md#migration-replay)は専用のインメモリ HSQLDB を使い、baseline に含まれる意図的に無効な SQL ファイルも用意しています。

## 検証済みの DB シナリオ {#verified-database-scenarios}

使い捨て Docker テストは PostgreSQL 18.4、lower-case-table-names が0と1の MySQL 8.4.13、MariaDB 11.4.14 で成功しました。方言による現在スキーマの取得、大小だけが違う名前の拒否、対象外の既存スキーマの保持、成功・失敗時の後片付け、既存 XML の保護、repeatable、除外設定したスキーマエクスポートとの双方向の SQL 差分ゼロを確認しています。MySQL では Connector/J の既定の database term を使い、JDBC のスキーマ取得は null を返します。

PostgreSQL のカタログ・toast・一時名前空間は再生時の一覧から除外し、使い捨て対象への明示指定も拒否します。再生が自身の一時表を作成している間も、別セッションの一時表は保持します。通常のエクスポート時のメタデータ探索は変更しません。PostgreSQL 18 が履歴表の主キー列に返す名前付き NOT NULL 制約は、履歴表の正規化で保持します。

これらのテストはコンテナの管理ユーザーを使い、制限された権限の組み合わせは未検証です。ほかのサーバー版や PostgreSQL 派生製品での再生は未検証です。baseline のテストでは、PostgreSQL の proddb から出力したスキーマ・カタログ両ルートの XML を replaydb で再生し、MySQL と MariaDB でもエクスポートした baseline のシナリオを一つずつ確認しています。出力 XML は編集せずに使います。外部キー・明示名の索引・ビューを含め、最後の構造と全 SQL の再生結果との双方向の生成差分がゼロであることを確認しています。HSQLDB では追加で設定検証、フックの順序、失敗時の保護をテストしています。
