# Desktop distribution notices

`third-party.json` records the 62 external runtime artifacts reviewed for the
current desktop dependency graph, including native classifiers. sqlapp project
JARs use the repository's own `LICENSE.txt`, `COPYING` and `COPYING.LESSER`.
Each external artifact is identified by Maven coordinates, filename and SHA-256.
The registry also records its upstream license declarations, source location,
embedded notices and supplemental documents with their original source URLs and
SHA-256 values. Multiple declared licenses retain their upstream meaning; this
list does not relicense those components under sqlapp's LGPL.

The review used each version's Maven POM (including inherited declarations),
binary and source JARs, and the upstream documents referenced in the registry.
In particular:

- The LZ4 Java adapter's Apache license and the bundled native LZ4 library's
  BSD notice are included separately. Hardwood's matching release license and
  source attributions are retained as well.
- ICU's release license includes its Unicode and third-party notices.
- Eclipse ELK, EMF and Xtext `about.html`/source notices are supplemented with
  the appropriate EPL 1.0 or 2.0 text. JTS's own dual-license and third-party
  notices are retained separately.
- GeoLatte's source headers specify LGPL v3 or later; both LGPL v3 and GPL v3
  texts are included, in addition to its embedded spatial-data notice.
- MySQL Connector/J's embedded license, including its Universal FOSS Exception,
  is retained.
- Native Zstandard and Snappy notices are included, along with the GCC runtime
  exception referenced by Snappy. The native libraries remain in their original
  JARs.
- Supplementary attribution files retain distinct copyright/license comments
  from the matching Maven source JAR, with the source-file reference for each.
  They contain notices, not application source code.

Supplemental provenance is recorded per file; a URL alone is never substituted
for a required license text. Only documents referenced by the current registry
are shipped. Historical supplemental files for removed dependencies remain in
the repository but are excluded from the generated bundle.

The December 2026 refresh removes the former Hadoop/Parquet, Netty, Jersey and
related transitive artifacts from the registry and reviews the currently
resolved versions, including ICU 79.1, ELK 0.12.2, Jackson 3.3.1 and POI 6.0.1.
SQL Server JDBC's MIT text retains its recorded upstream provenance; its
14.1.1 preview source JAR supplies the matching release's attribution and
embedded-code notices.

The runtime reconciliation also reviews Jakarta Validation 3.1.1, Jakarta
Persistence 3.2.0 and Commons Lang 3.22.0. The former javax Persistence and Validation
APIs, Commons Logging and the Log4j JCL bridge are no longer shipped. Matching
POM declarations, binary notices and distinct source headers are retained without changing dependency
versions.

## Build and verify

From the repository root:

```powershell
.\gradlew.bat :sqlapp-swing:verifyDistributionLicenses
.\gradlew.bat :sqlapp-swing:verifyDesktopImage
.\gradlew.bat -p build-logic test --tests dev.sqlapp.build.LicenseBundleTest
```

`generateThirdPartyNotices` checks the complete external runtime artifact set
against the registry and validates every JAR, embedded notice and supplemental
file hash. It generates `legal/third-party/THIRD-PARTY-NOTICES.txt`, the registry,
and the referenced offline documents in `installDist`, `distZip` and `distTar`.
Desktop packages inherit the same material. Builds do not download legal texts.
The verification compares the installed and packaged notices byte for byte.

Desktop packages additionally include `legal/java` in their application folder: root license/exception
files, `release`, and every file under `legal/` from the actual Java 25 toolchain
selected for packaging. `desktopRuntime` and `verifyDesktopImage` also check
that the linked and packaged runtime's module notices match that JDK. The
vendor's root notices are preserved even if `jlink` only copies module notices.
The Java-required distributions do not ship a JDK and therefore omit this JDK
notice bundle.

## Dependency updates

1. Run `:sqlapp-swing:thirdPartyLicenseInventory`. The report is written to
   `sqlapp-swing/build/reports/licenses/runtime-artifacts.json` and contains no
   local cache paths. It does **not** approve dependencies or update the registry.
2. Compare every added, removed, changed or reclassified artifact with
   `third-party.json`. Review the matching release POM, source/binary notices,
   and any notices for code embedded inside that artifact. Follow references
   such as Netty's `license/` files, not just the main license name.
3. Preserve required missing documents under `supplemental/`, record their
   provenance and hashes, and update the affected registry entries. Preserve
   upstream bytes; `.gitattributes` prevents newline conversion of these files.
4. Run the checks above and rebuild the distribution. Unknown artifacts,
   classifiers, replaced binaries and missing/changed notices fail packaging.

The `source` fields identify upstream source releases. This notice bundle does
not include complete corresponding source or create a written source offer.
For releases that require source delivery (including the chosen JDK and
copyleft dependencies), provide the matching source and required build material
alongside the binary release in accordance with those components' terms.
This file inventory does not substitute for that separate release obligation.
