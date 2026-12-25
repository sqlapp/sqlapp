# core依存ライブラリのセキュリティレビュー {#core-dependency-security-review}

開発版0.94.0について、2026-12-16に[公開済み0.92.0の依存一覧](https://repo.maven.apache.org/maven2/com/sqlapp/sqlapp-core/0.92.0/sqlapp-core-0.92.0.pom)を起点にレビューしました。
MvnRepositoryのバージョンページはアクセス確認に阻まれて取得できませんでした。
直接依存が安全だと仮定せず、推移的依存も含め、Maven座標と解決済みバージョンを
[OSV API](https://api.osv.dev/v1/querybatch)に照会して確認しています。

| ライブラリ | 以前の解決済みバージョン | 選択したバージョン |
| --- | --- | --- |
| Hadoop common / MapReduce client | 3.4.2 | 3.4.3 |
| Log4j API / core / JCL | 2.26.0 | 2.26.1 |
| Jackson 3 core / databind / データ形式 | 3.1.3 | 3.3.1 |
| Jackson 2 core / databind / JAX-RS / JAXBモジュール | 2.14.3 | 2.21.10 |
| Netty系列 | 4.1.118.Final | 4.2.22.Final |
| Guava | 27.1-jre | 33.8.0-jre |
| Commons Configuration | 2.10.1 | 2.15.1 |
| Nimbus JOSE+JWT | 9.37.2 | 10.11.1 |
| ZooKeeper / Jute | 3.8.4 | 3.9.7 |
| Bouncy Castle provider | 1.78.1 | 1.87 |
| Kerby系列 | 2.0.3 | 2.1.2 |
| Snappy Java | 1.1.10.7 | 1.1.10.12 |
| Aircompressor | 2.0.2 | 2.0.3 |
| Apache POI / OOXML / scratchpad | 5.5.1 | 6.0.1 |

その後、coreとcommandの両方でPOIを[6.0.1](https://poi.apache.org/changes.html)に更新しました。
CVEに分類されない堅牢性の修正も含みます。照会時点では5.5.1自体にもOSVの一致はありませんでした。
POI 6は非推奨APIを削除しています。[アップグレードの注意](../upgrading.md#apache-poi-6)を参照してください。
sqlappは、POI 6で数式キャッシュの既定が変わった `DataFormatter` を使用していません。
既存のXLS/XLSXテストでは、古いキャッシュ値がある場合の数式評価を明示的に検証しています。

Hadoopは既存の3.4系列内で更新しましたが、それだけで推移的依存の全指摘が解消されるわけではありません。
NettyとJackson 3のBOMでGradleの解決をそろえ、明示的な実行時依存でMaven POMにも修正版を伝えます。
Mavenアプリは推移的ライブラリの依存管理を継承しません。直接のNetty依存をHadoopより前に置き、
同じ深さでのMavenの依存調停が `netty-all` の更新済み系列を選ぶようにしてください。
これらは以前から推移的に導入されており、sqlappモジュールの依存は追加していません。
sqlappのJackson 3 APIとは別に、HadoopにはJackson 2も必要です。

Hadoopの両入口からJetty 9.4のHTTP・WebSocketライブラリを除外しました。
`PlainParquetConfiguration`、`LocalInputFile`、`LocalOutputFile` を使うローカルParquetの読み書きには不要です。
Jetty 9.4には、[HTTP Authority/Host不一致](https://osv.dev/vulnerability/GHSA-7p3p-8qv8-m2vh)を含む全指摘を修正した
公開Maven Central版がありません。ZooKeeperが新たに導入するLogbackも、既存のLog4jと重複し、
追加のLogbackの指摘を招いたため除外しました。

sqlappのJava API、Schema XML、設定は変更していません。推移的クラスパスからJettyやLogbackを借用していたアプリは、
自分でサポート対象の依存を宣言する必要があります。sqlapp経由でHadoop HTTPサービス、YARN、ZooKeeperサーバーを
実行することは、検証済みのローカルParquet経路の対象外です。オフラインテストやパッケージ脆弱性スキャンだけでは、
ネイティブライブラリやベンダー連携の動作は確認できません。

## coreのParquetライブラリ {#parquet-libraries-in-core}

`sqlapp-core` は現在、Hardwood 1.1.0.CR2、Snappy Java 1.1.10.12、zstd-jni 1.5.7-3、
at.yawk.lz4:lz4-java 1.15.0を実装依存として含みます。旧 `sqlapp-parquet` 成果物は廃止しました。
Apache Parquet Java、Hadoop、旧Aircompressorは本番・テスト依存から削除しています。
独自のページ展開処理も削除し、Hardwoodがコーデックを読み込み、不足する任意コーデックを明示的に報告します。
このリリースのライターAPIは実験的です。

更新時には `ParquetTableIOTest`、`StructuredFileImportTest`、`ParquetCommandsTest` を実行してください。
coreのフィクスチャはHardwoodを直接使用し、commandのテストはDuckDBで圧縮入力と出力を独立に確認します。
Hardwood既定のメモリマッピングは解放をGCに依存し、Windowsでの即時置換を妨げるため、ローカル入力では
ファイルチャネルの位置指定読み取りを使用します。

以下の依存バージョン指定とスキャン件数は過去の記録であり、Hardwoodの依存グラフをスキャンした結果ではありません。
`sqlapp-elk-svg` のGuavaと、`sqlapp-gradle-plugin` の `groovy-yaml` 用Jackson 2は、各モジュールが独立に管理します。

## 検証範囲 {#verification-scope}

最終的な `sqlapp-core:runtimeClasspath` はBOMを含む147のMavenコンポーネントでした。
レビュー当日のOSV一括応答には一致するアドバイザリがありませんでした。これはDBの一時点の情報であり、
将来や未報告の脆弱性がない保証ではありません。テスト専用依存、他モジュール固有の依存、第三者JARに
組み込まれたクラスは別途監査していません。利用アプリはバージョンを上書きできるため、自分の解決済みグラフをスキャンしてください。

POI 6.0.1更新後に両実行時グラフを再スキャンし、coreは147、commandは155コンポーネントで、いずれもOSVの一致は0でした。
POIの推移的依存はXMLBeans 5.4.1、Commons IO 2.22.0、Commons Codec 1.23.0、Commons Collections 4.6.0に解決しました。
`poi-ooxml-lite` を含む4つのPOI成果物はすべて6.0.1でした。

対象を絞ったParquet / JSON / YAMLテストは18件成功しました。

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test `
  --tests dev.sqlapp.data.schemas.rowiterator.ParquetTableIOTest `
  --tests dev.sqlapp.util.JsonUtilsTest `
  --tests dev.sqlapp.util.JsonConverterTest `
  --tests dev.sqlapp.util.YamlConverterTest
```

POMとGradleモジュールメタデータの生成も実行しました。既存のJavadocタスクは、設定済みの除外と
`failOnError=false` の下でエラーを報告します。Gradleが正常終了してもJavadoc生成の成功を意味しません。
成果物の公開と外部DBへの接続は行っていません。

core全体は2,630テスト、失敗・エラー0、スキップ1件（`CachedScriptEvaluatorTest.testGetEvalExecutor`）でした。
commandのParquet/YAMLテストは8件、失敗・エラー0でした。

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test
.\gradlew.bat -g .gradle :sqlapp-command:test `
  --tests dev.sqlapp.data.db.command.export.ParquetCommandsTest `
  --tests dev.sqlapp.data.db.command.export.YamlTest
.\gradlew.bat -g .gradle :sqlapp-core:generatePomFileForMavenJavaPublication `
  :sqlapp-core:generateMetadataFileForMavenJavaPublication
```

生成POMの直接依存の修正版と除外を確認しました。Maven CLIによる利用側ビルド、command/plugin全体、外部DBテストは未実行です。
生成したビルド成果物はコミットしていません。このレビュー記録には現在日本語訳があり、以下の未翻訳件数は過去の検証時点を表します。

## POI 6の追加検証 {#poi-6-follow-up-validation}

対象を絞ったExcelテストは22件成功しました。その後のcore全体再実行は2,630件、失敗・エラー0、スキップ1件でした。
commandのファイル読取・変換、辞書、ジェネレーターテストは158件、失敗・エラー0、スキップ3件
（外部サーバーが必要な `GeneratorBulkInsertServerTest`）でした。本番・テストのJavaソースはPOI APIへの適応なしでコンパイルできました。

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test --tests '*Excel*'
.\gradlew.bat -g .gradle :sqlapp-core:test :sqlapp-command:test `
  --tests '*TableFileReaderTest' --tests '*ImportFileReadingTest' `
  --tests '*ConvertDataCommandTest' --tests '*UpdateDictionariesCommandTest' `
  --tests '*Generator*'
```

英日アップグレード案内を更新し、意味の一致を確認して、そのページだけの原文ハッシュを更新しました。
当時の翻訳チェックは未翻訳1件（このレビュー記録）、古い訳・不正な訳0件でした。
`npm --prefix site test` は5件成功し、既存の `demo-tabs.test.mjs` が失敗しました。
このテストは `basicDetailLayout.html` にjQueryのハッシュナビゲーションコードを期待していましたが、
当時のテンプレートにはそのコードがありませんでした。POI更新ではこれらのファイルを変更していません。
command/plugin全体、サイト本番ビルド、外部DBテストは実行しませんでした。

## 追加の依存バージョン整合 {#additional-dependency-alignment}

Netty 4.2.22とJackson 3.3.1への追加更新では、最初はBOMだけが変わり、Maven POMに古い明示バージョンが残っていました。
現在はNettyの直接依存3件、Jackson 3の直接依存5件をすべてBOMと一致させています。
ZooKeeperとJuteは両方を3.9.7に明示固定し、Mavenの最も近い依存の選択でJute 3.8.8が残らないようにしています。
Hadoop用のJackson 2は2.21.10のままです。Jackson 3は別系列であり、その置き換えではありません。

`aircompressor-v3:3.17` への置換を試みたところ、Parquetの旧 `aircompressor:2.0.2` が実行時グラフに残り、
[CVE-2025-67721](https://github.com/advisories/GHSA-vx9q-rhv9-3jvg)が再び入りました。
未使用のv3依存を削除し、旧依存を再度2.0.3に明示しました。Parquet 1.17は旧Javaパッケージを使うため、
v3をそのまま代替にはできません。

これらはsqlappのJava APIシグネチャ、Schema XML、コマンド設定を変更しません。
Nettyのネットワーク動作とZooKeeperサーバー連携には独自の統合検証が必要で、オフラインのParquet/JSON/YAML確認では
その互換性は確認できません。これらの確認による公開は行いません。

修正後のcore実行時グラフは158コンポーネント、commandは166で、両方ともOSVの一致は0でした。
生成core POMのNetty 4.2.22.Final、Jackson 3.3.1、ZooKeeper/Jute 3.9.7、旧Aircompressor 2.0.3を確認しました。
Maven CLIでの利用側ビルドは未実行です。対象を絞ったcoreテスト18件と依存先のcommandテスト16件が、
スキップ・失敗なしで成功しました。

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test `
  --tests '*ParquetTableIOTest' --tests '*JsonUtilsTest' `
  --tests '*JsonConverterTest' --tests '*YamlConverterTest' `
  :sqlapp-command:test --tests '*ParquetCommandsTest' --tests '*YamlTest' `
  :sqlapp-core:generatePomFileForMavenJavaPublication
```

続くcore全体実行では、出力を確認せずルート配列を書き出していた `TomlConverterTest` の2ケースが最初に失敗しました。
Jackson 3.3は[不正なルートTOML出力](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.3)を拒否するように修正しています。
テストはリストを `items` の下にシリアライズして往復一致を確認し、ルート配列の拒否も明示的に検証する形に直しました。
本番シリアライザーに回避策は追加していません。英日アップグレード案内に記録したとおり、
コンバーターの直接利用側はオブジェクトをルートにする必要があります。コマンドの行エクスポートは既にそうなっています。

修正後のTOMLテストは4件すべて成功し、commandのファイル読取・変換テストは49件成功しました。
最後のcore全体再実行は2,631件、失敗・エラー0、スキップ1件（`CachedScriptEvaluatorTest`）でした。

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test --tests '*TomlConverterTest' `
  :sqlapp-command:test --tests '*ImportFileReadingTest' --tests '*ConvertDataCommandTest'
.\gradlew.bat -g .gradle :sqlapp-core:test
npm --prefix site run translations
```

アップグレード案内のハッシュだけを内容確認後に受け入れた当時の翻訳検証は、引き続き未翻訳1件（この記録）、
古い訳・不正な訳0件でした。command/plugin全体、Nettyのネイティブ転送、外部DB、ZooKeeperサーバー連携は未実行でした。
