---
name: sqlapp-change-schema-model
description: Change sqlapp shared Schema objects, identifier resolution, XML persistence or schema comparison. Use for adding model properties, changing collection semantics or fixing clone/XML/diff consistency; vendor-only catalog and SQL changes belong in the dialect workflow.
metadata:
  internal: true
---

# Change the shared Schema model

Read `sqlapp-core/AGENTS.md`, `docs/development/design-principles.md` and
`docs/schema/model.md`. Resolve paths from the repository root.

## Establish the smallest model change

Find the affected object in `sqlapp-core/src/main/java/dev/sqlapp/data/schemas`
and compare a neighboring property with the same semantics. Trace its setters,
collection ownership, reader handler, writer, clone and comparison behavior rather
than assuming a field is automatically handled everywhere.

Use `SchemaTest`, `ColumnTest` and their base `AbstractDbObjectTest` in
`sqlapp-core/src/test/java/dev/sqlapp/data/schemas` to learn existing round-trip
assertions. Read the base tests: inherited coverage can hide missing assertions
for a newly introduced property.

Before implementation, identify consumers in metadata readers, SQL factories,
commands and renderers. Explain why a shared concept is needed instead of a local
dialect fix. State null/default semantics, XML representation and comparison
policy; an unknown metadata value must not silently become a positive assertion.

## Preserve the complete object lifecycle

- Keep parent ownership and relationship references valid after add, remove,
  clone and XML read. Test independence of mutable cloned children.
- Resolve names through existing collections and resolvers. Check catalog/schema
  ambiguity, quoted names, case sensitivity, missing names and requested order.
  For viewpoints, start from `SchemaViewpointResolverTest`; keep Loader closure
  out of the viewpoint model.
- Follow existing XML omission rules for defaults. Do not require duplicate
  identifiers that the model can resolve. Test both omitted and explicit values.
- Decide whether the property participates in ordinary diff, full comparison or
  neither. Read `DefaultSchemaEqualsHandlerSequenceValuesTest` for an example of
  intentional exclusion; do not copy that policy to unrelated properties.
- If the change affects DDL recreation, test the owning dialect's generated SQL
  as well as the model round trip. Keep vendor syntax in the dialect module.

## Verify and document

Run the changed class first, for example on PowerShell:

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'dev.sqlapp.data.schemas.ColumnTest'
```

Then run core and directly affected consumer tests according to
`docs/development/build-and-test.md`. Add structural assertions for the changed
property; a round trip that only checks object existence is insufficient.

Update `docs/schema/model.md` or the relevant feature guide for public behavior.
Use `sqlapp-docs-sync` for changed published pages. Before 1.0, replace incorrect
APIs or XML forms together with their callers and fixtures; report each
incompatible change and update `docs/upgrading.md` when published users must act.

Report model/XML/diff changes, affected modules, tests actually run and untested
dialect paths. A model test alone does not establish database recreatability.
