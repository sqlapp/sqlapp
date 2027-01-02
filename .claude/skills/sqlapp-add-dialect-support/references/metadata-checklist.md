# Dialect metadata fidelity

Use the applicable cases when enhancing or reviewing metadata readers. Establish
DB/version semantics from authoritative vendor or JDBC documentation and the
actual sqlapp implementation; do not copy another Dialect's mapping without
checking it. Preserve distinctions through reader -> Schema -> XML -> generated
DDL. A generated-SQL test does not establish that a real DB accepts the SQL.

## Type dimensions

- Distinguish character length, byte length, numeric precision/scale and temporal
  fractional-second precision. `length` follows the DB/type semantics
  and must hold the declared size; the model keeps no separate byte length. Trace the actual shared properties
  and type registration before choosing a destination for a catalog field.
- Do not confuse display width, storage size or binary precision with decimal
  precision. Preserve unspecified/unknown versus explicit zero; account for
  unbounded lengths and negative scales only where the DB/type supports them.
- Check columns, routine parameters and return types, including any separate
  mapping paths. Test explicit and omitted dimensions, zero scale, multibyte
  length and relevant supported boundaries. Verify the recreated type, not just
  the intermediate metadata value.
- Verify per-data-type round-trips (`metadata -> CREATE -> re-read -> diff()/ALTER`)
  across all supported type families, including unbounded vs parameterized scalars
  and composite/nested types (`ARRAY<...>`, `STRUCT<...>`, `RANGE<...>`, etc.).
  Ensure `DbDataType` default precision/scale are not silently emitted for
  unbounded types, that `Column.setDataTypeName` normalization does not strip
  required whitespace/syntax from composite types, that column modifiers read by
  the reader (such as `collation`, defaults, and remarks) are actually emitted
  by the DDL builder, and that catalog-vs-DDL nullability or modifier
  asymmetries (such as catalog-reported `NOT NULL` on `ARRAY` columns where DDL
  rejects `NOT NULL` or `ALTER COLUMN DROP/SET NOT NULL`) and engine-synthesized
  constraint names (such as unnamed `PRIMARY KEY`) do not break `CREATE`,
  `ALTER`, or no-op `diff()`.

## Routine identity and argument order

- First establish whether the DB/version supports same-name routine overloads,
  and under which identity rules. Where supported, use the DB's routine ID,
  specific name or documented signature identity consistently in retrieval,
  joins, grouping and model attachment. Do not group by routine name alone or
  assume return types or OUT parameters always distinguish overloads.
- Only require overload handling/tests where supported. Do not introduce overload
  machinery for a DB that prohibits it. Independently of overload support,
  preserve catalog/schema identity and distinguish Function/Procedure where the
  DB permits a name collision between them.
- Order arguments by the documented declaration ordinal, with explicit query
  ordering or sorting. Do not depend on result-set order or parameter names.
  Distinguish return-value rows from declared parameters using the DB/JDBC
  semantics, including ordinal conventions, IN/OUT/INOUT and unnamed parameters.
- Test out-of-name-order arguments and a routine with no arguments. Where
  supported, test same-name overloads with different parameter types/dimensions,
  and confirm that their arguments and return metadata remain separate. Check
  same-name routines in different schemas independently of overload support.
  Verify generated CREATE and signature-based DROP/ALTER where applicable.

## Other metadata boundaries

- Preserve composite PK/index column order and FK source-to-target column pairs.
  Distinguish index key columns from INCLUDE columns and retain ASC/DESC and
  expression semantics where supported. Test nonalphabetical composite columns.
- Resolve objects by their complete DB identity; check quoted names, case rules,
  reserved words and same-name objects in different schemas. Do not normalize
  names in a way that merges distinct objects.
- Select the recreatable representation: body/query in `statement` plus reliable
  modeled components, or complete executable CREATE DDL in `definition` when
  reliable decomposition is unavailable. Avoid omitting required components or
  emitting CREATE twice. Verify recreation, not only nonempty definition text.
- Preserve unknown/unspecified metadata instead of inventing zero, false or empty
  values. Check default expressions, generated/identity attributes and constraint
  states only as relevant to the change; sequence `nextValue` means the next
  value to be issued, not the last issued value.
- Compare catalog values used in filters and branches (object, routine and
  constraint types) with the values the DB really returns. A wrong literal hides
  objects without an error.
- Read properties outside the columns too: table options, view column lists and
  schema descriptions. Decode the escapes of catalog text and encode them again
  with the literal rules of the DB.
- Keep the reported name as the key until child rows are attached; remove a
  prefix that the catalog adds only after that. Test two tables in one schema
  whose constraints have the same name.
- Do not catch an exception and return an empty result: missing permission must
  differ from "no objects".
- Check both sides of version boundaries for catalog columns and SQL syntax,
  resolver selection and inherited behavior in derived Dialects.
- Use set-based retrieval. Verify that joins retain objects with no child rows
  (for example a no-argument routine) and do not multiply child elements. Check
  query counts where practical; document a concrete reason for unavoidable
  per-object queries.

Keep tests scoped to the changed semantics and supported DB features. Report
which checks used fixtures/generated SQL and which used an authorized real DB,
with exact versions and remaining gaps. Do not access an external DB merely
because this checklist calls for a round-trip check.
