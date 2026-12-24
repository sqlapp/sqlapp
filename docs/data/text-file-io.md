# Text file I/O

[Data processing](README.md)

`dev.sqlapp.util.file` provides CSV and TSV readers and writers, and readers and
writers for records of fixed byte length.
Use try-with-resources to close parsers and writers. Calling `read()` on a
`CsvParser` or `TsvParser` starts parsing automatically; subsequent calls
continue from the current position and return `null` at EOF. An explicit
`beginParsing()` call remains supported.

The constructors take a callback that changes the settings; leave it empty for
the defaults:

```java
try (var parser = new CsvParser(reader, settings -> {
	settings.setDelimiter(';');
	settings.setLineSeparatorDetection(false);
	settings.setLineSeparator("\n");
})) {
	parser.readAll((row, index) -> System.out.println(String.join("|", row)));
}
```

The settings types are `CsvParserSettings`, `TsvParserSettings`,
`CsvWriterSettings` and `TsvWriterSettings`. A setting that is not set keeps the
default. By default `CsvParser` reads what Excel writes: it detects the line
separator, reads `""` as an empty string and an empty field as `null`, keeps
spaces, has no comment lines, and rejects an unescaped quote in a quoted value.
`TsvParser` decodes `\t`, `\n`, `\r` and `\\`, removes spaces around values
and skips lines that start with `#`. Parsers reject a value longer than 4096
characters or a record with more than 512 values unless `setMaxCharsPerColumn`
and `setMaxColumns` say otherwise; writers do not limit them. `FileType.CSV`,
`SSV` (semicolons) and `TSV` create parsers and writers with the defaults.

`FixedByteLengthParser` reads records using the configured field byte lengths
plus the encoded `lineBreak` bytes (LF by default). `readAll()` delivers each
complete record, including its line-break bytes, with a zero-based index.
`readAllRecord()` converts complete records to Schema rows. Both methods
accumulate short stream reads and throw `EOFException` if EOF occurs partway
through a record, including a missing final configured line break. Complete
records preceding the failure have already been delivered. Set `lineBreak` to
an empty string for records without line separators.

When writing Schema rows, `FixedByteLengthWriter` checks the encoded byte length
of each value. A value exceeding its configured field width causes an
`IllegalArgumentException` identifying the field, required bytes and configured
width; the rejected row is not written. Earlier rows remain written. Field
widths are measured in bytes, so multi-byte characters may require more space
than their character count suggests.

Default field widths are unchanged. For example, the default `INT` width is
10 bytes, while `Integer.MIN_VALUE` requires 11. Set the field length explicitly
through the field settings callback when the file format needs that range.

Every configured field must have a positive byte length. Types whose width
cannot be inferred, such as `DECIMAL`, require an explicit field length.
Invalid settings are rejected before a writer opens or truncates its output
file. An empty padding string is invalid for left or right padding.

`NO_PADDING` requires each encoded value to exactly fill its field width and
copies those bytes unchanged. With left or right padding, the remaining width
must be an exact multiple of the encoded padding length; otherwise the row is
rejected rather than splitting a multi-byte padding character.

NULL values are rejected with an `IllegalArgumentException` naming the field.
Choose an explicit non-null representation in the source rows when your file
format needs to represent NULL. Rows rejected for NULL, padding or width errors
are not written; earlier complete rows remain written.
