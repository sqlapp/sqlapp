# Schema design

The Schema designer of sqlapp Desktop stores the Schema being designed here as
`catalog.xml`, with the table positions in `catalog.layout.yaml` and the renames since the
baseline in `catalog.renames.yaml`. Commit all of them.
`generateDesignDiffSql` generates the SQL from `schemas/baseline/catalog.xml` to it.
