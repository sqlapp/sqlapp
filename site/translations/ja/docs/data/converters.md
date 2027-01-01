# 値の変換(`sqlapp-core`) {#value-conversion-sqlapp-core}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

`Converters` は、スカラー値、配列、コレクション、JDBC 値、および選択された日付/時刻型を変換するための共通のエントリ ポイントです。これは、sqlapp のファイルおよびデータベースのワークフローによって使用され、アプリケーション コードから直接呼び出すこともできます。

アプリケーション全体の設定には共有デフォルトレジストリを、局所的な書式やデフォルト値の設定には独立したインスタンスを使用してください。

```java
import java.math.BigDecimal;
import java.util.List;

import dev.sqlapp.data.converter.Converters;

Converters converters = new Converters();

Character letter = converters.convertObject("日", Character.class);
char[] text = converters.convertObject("日本語", char[].class);
boolean[] flags = converters.convertObject(
        List.of("yes", "off"), boolean[].class);
Number number = converters.convertObject("12.50", Number.class);

assert number instanceof BigDecimal;
```

`Converters.standard()` は、内部処理・メタデータ・SQL リテラル・再開トークン・ハッシュ変換に使う不変の組み込みレジストリを返します。ユーザーデータの書式や JDBC 値変換をアプリケーション全体でカスタマイズするには、起動時に一度だけ `SqlappConfig` を設定してください。

```java
import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;

SqlappConfig.setDefault(SqlappConfig.getDefault().toBuilder()
        .converters(Converters::toIsoDateFormat)
        .build());
```

局所的な設定には `new Converters()` を使用し、複数スレッド間で共有する前に `freeze()` を呼んでレジストリと組み込みコンバーターを凍結してください。`SqlappConfig.Builder.converters(Converters)` は凍結済みのインスタンスを要求します。`AbstractConverter` または `AbstractArrayConverter` を継承しない独自の `Converter` 実装は凍結保証の対象外です。

可変レジストリへの個別コンバーターの登録・置換には `put(...)` を使用します。
`setConverterMap(...)` は、渡された Map をコピーして全登録を置換し、検索キャッシュを消去します。
個別登録でも、継承関係による検索結果と未対応型のキャッシュを無効化しつつ、enum ごとの個別設定は維持します。
Map、キー、コンバーターの null は登録を変更する前に拒否します。

`getConverterMap()` は登録の読み取り専用スナップショットを返し、継承関係による検索キャッシュは含みません。
含まれるコンバーター自体は凍結前まで設定可能で、深いコピーではありません。
置換後に入力 Map を変更してもレジストリは変化しません。

## 一般的な変換動作 {#common-conversion-behavior}

 | ターゲット | 受け入れられた入力と結果 | 
|---|---|
 | `Character` / `char` | UTF-16 コード単位を 1 つだけ含む `Character` または `CharSequence` | 
 | `Character[]` | `CharSequence` 全体、または配列、コレクション、イテラブル、JDBC 配列、1 つのスカラー値からの要素変換。null 要素は保持されます |
 | `char[]` | 完全な `CharSequence`、または配列、コレクション、反復可能配列、または JDBC 配列からの要素変換 | 
 | `Boolean` とブール配列 | Boolean 値と、`true`/`false`、`yes`/`no`、`1`/`0` などの設定されたテキスト/数値形式 | 
 | `Number` | 既存の `Number` 値、または構成された数値クラスに解析された他の値。デフォルトは`BigDecimal`です | 
 | Java列挙型 | レジストリの列挙型変換設定に従う列挙型名 | 
 | `MonthDay`, `Month`, `DayOfWeek` | ISO テキスト、サポートされている数値、または必須フィールドを含む日付/時刻入力 | 

プリミティブ ターゲットには null を含めることはできません。 null 要素は、`char` の場合は `\0`、`boolean` の場合は `false` など、基本的なデフォルトになります。ラッパー配列は null 要素を保持します。アレイ全体の null 入力は、設定された既定の動作に従い、別のデフォルトが指定されていない限り、null になります。

配列変換は新しい配列を返します。 `Supplier` によって提供される構成済みの配列のデフォルトは、デフォルトが要求されたときに評価され、返された配列がコピーされます。

配列コンバーターは、入れ子のサプライヤーやオプショナルを展開してから対象の変換を適用します。
文字列から文字配列への分割も同じ経路を通ります。
`copy(...)` メソッドは変換と同じ入力を受け付け、要素を対象の型に変換してから可変要素をコピーするため、
結果は元の値から独立しています。null 入力のコピーは null を返します。

## Character変換 {#character-conversion}

`Character` は 1 つの UTF-16 コード単位を表します。空の入力では、構成されたデフォルトが生成されます。最初は、`Character` の場合は null、`char` の場合は `\0` です。空白は文字であり、保持されます。

サロゲート ペアで表される補足 Unicode コード ポイントを含む、複数のコード単位を含む入力は、1 つの `Character` に変換できません。このようなテキストには `String` または `char[]` を使用します。

```java
Character space = converters.convertObject(" ", Character.class);
char[] supplementary = converters.convertObject("𠮷", char[].class);
```

数値入力は文字コードとして解釈されません。無効なスカラー入力では、切り捨てられるのではなく、`ConverterException` が発生します。

## Boolean 配列 {#boolean-arrays}

Boolean 配列は、すべての要素に対して構成されたスカラー `BooleanConverter` を再利用します。これにより、受け入れられる true/false トークンと、スカラー変換と配列変換の間での不明な値の処理の一貫性が維持されます。

```java
Boolean[] nullable = converters.convertObject(
        List.of("true", "0"), Boolean[].class);
boolean[] primitive = converters.convertObject(
        new String[] { "yes", "no" }, boolean[].class);
```

null 要素を false と区別できるようにする必要がある場合は、`Boolean[]` を使用します。

## 数値変換 {#number-conversion}

`Number` ターゲットは、レジストリの `NumberConverter` を使用します。既存の `Number` インスタンスは保持されます。サポートされているその他の値は、構成された数値クラスに変換され、デフォルトは `BigDecimal` になります。

```java
Number decimal = converters.convertObject("42.25", Number.class);
```

アプリケーションで別の既定の数値表現または数値形式が必要な場合は、独立した `Converters` インスタンスで `setNumberConverter(...)` を使用します。
具体的な数値ターゲットへの変換では、対応するコンバーターと範囲のルールが引き続き使用されます。
整数型への変換では、小数部分をゼロ方向に切り捨てます。設定した `NumberFormat` でロケール依存の文字列を解析する場合も同様です。
文字列全体が有効である必要があり、末尾に数値以外の文字がある場合や、切り捨て後の値が対象の型の範囲外になる場合は、`ConverterException` が発生します。

## Duration の近似換算 {#duration-approximation}

`DurationConverter` は、Interval文字列、`IntervalValue`、`Period`（対応する他の暦の期間も含む）を
同じ規則で近似換算します。年と月をまず総月数にまとめ、12か月のまとまりを365.25日、
残りの月を1か月あたり30日として計算します。1日は24時間とし、時刻部分はナノ秒精度を保持します。
負の値や、年と月で符号が異なる値も、正規化してから変換します。

たとえば、`P12M`、`P1Y`、`Period.ofMonths(12)` はすべて365.25日になります。
これは基準日を持たない固定の近似であり、正確な暦の計算ではありません。
12か月の境界をまたぐと加算性が成り立たず、6か月を2回個別に換算した合計と、12か月を換算した値は異なります。
実際の経過時間が必要な場合は、開始日とタイムゾーンを明示して暦の期間を適用し、経過時間を測定してください。
厳密な変換を行う `IntervalValue.toDuration()` メソッドは、引き続き月や暦日を含む値を拒否します。

## 月、日、曜日タイプ {#month-day-and-weekday-types}

```java
import java.time.DayOfWeek;
import java.time.Month;
import java.time.MonthDay;
import java.util.List;

MonthDay anniversary = converters.convertObject("--02-29", MonthDay.class);
Month month = converters.convertObject(12, Month.class);       // DECEMBER
DayOfWeek day = converters.convertObject(1, DayOfWeek.class); // MONDAY
MonthDay[] dates = converters.convertObject(
        List.of("--01-01", "--12-31"), MonthDay[].class);
```

`MonthDay` は、ISO `--MM-dd` テキストを使用します。 `--02-29` などの有効な閏日テキストが受け入れられます。 `--02-30` や `--04-31` などの不可能な日付は失敗します。 Null および空白のみのテキストは、構成されたデフォルト (最初は null) を返します。

`Month` は、整数 1 から 12 を受け入れます。 `DayOfWeek` は、ISO 整数 1 から 7 を受け入れます。月曜日は 1、日曜日は 7 です。 Integer テキストも受け入れられます。小数、範囲外の値、整数のオーバーフローは切り捨てられずに失敗します。

これらのタイプは、`java.sql.Date` および必要な日付フィールドを含む `TemporalAccessor` から抽出することもできます。 `OffsetDateTime` および `ZonedDateTime` のローカル日付値は保持されます。コンバーターは、`Instant` のタイム ゾーンや欠落している日付フィールド、または不完全な時間値を作成しません。

`JANUARY` や `MONDAY` などの既存の列挙名形式は引き続き使用できます。空の列挙型テキストが null になる必要がある場合は、最初に使用する前に `setEnumEmptyToNull(true)` を呼び出します。

## オプション、サプライヤー、反復可能、および JDBC 入力 {#optional-supplier-iterable-and-jdbc-input}

コンバータは、ターゲット コンバータを適用する前に、サポートされている `Optional` および `Supplier` 入力のラップを解除します。配列コンバーターは、Java 配列、コレクション、イテラブル、および `java.sql.Array` 値を受け入れます。

JDBC 配列が使用される場合、sqlapp はその要素を読み取り、成功した変換パスと失敗した変換パスの両方で JDBC 配列を解放します。呼び出し元は、JDBC 接続、結果セット、および値を生成したステートメントに対して引き続き責任を負います。

## 障害対応 {#failure-handling}

変換失敗には `ConverterException` が使用されます。アプリケーションがそのコンバーターのフォールバック/デフォルトを意図的に構成していない限り、例外を無効な入力として扱います。すべてのテキスト値がトリミングまたは強制されるとは想定しないでください。空白、空のテキスト、null、不明なブール トークン、オーバーフロー、および不完全な日付/時刻値はターゲット固有の動作をします。

ファイル変換の場合は、ソース ファイルを置き換える前に、結果のデータを検証します。 Gradle `ConvertDataTask` は、`removeOriginalFile` が有効な場合にオリジナルを削除できます。その安全な既定のワークフローとプロパティについては、[カスタムタスクとバージョン管理された移行](../gradle-plugin/custom-tasks-and-migrations.md#convert-saved-data-files) で説明されています。

## レジストリの拡張 {#extending-the-registry}

`CharacterConverter`、`MonthDayConverter`、`MonthConverter`、`DayOfWeekConverter` などの個々のコンバーター クラスは、1 つのターゲット タイプのみが必要な場合に直接使用できます。ワークフローが複数のランタイム ソースおよびターゲット タイプにわたって一貫したディスパッチを必要とする場合は、`Converters` を使用します。

アプリケーションの初期化中に、レジストリが値を処理する前に、専用レジストリにコンバータを登録または置換します。これにより、1 つのインポートまたはエクスポート操作内で異なる変換ポリシーが混在することが回避されます。

コンバータ回帰テストでは、JDBC 配列スタブを使用し、外部データベースを必要としません。リポジトリの寄稿者は、[sqlapp のビルドとテスト](../development/build-and-test.md) で説明されているように、集中的なコンバータ テストを実行できます。
