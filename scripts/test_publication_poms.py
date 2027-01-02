"""Check freshly generated publication POMs; see build-and-test.md.

Also generate :sqlapp-jdbc:generatePomFileForMavenJavaPublication and
:sqlapp-jdbc:generateMetadataFileForMavenJavaPublication for the optional feature check.
"""

from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def pom(module, publication):
    return ET.parse(ROOT / module / "build" / "publications" / publication
                    / "pom-default.xml").getroot()


class PublicationPomTest(unittest.TestCase):
    def test_jdbc_bean_validation_remains_optional(self):
        document = pom("sqlapp-jdbc", "mavenJava")
        dependencies = {
            dependency.findtext("m:artifactId", namespaces=NS): dependency
            for dependency in document.findall("m:dependencies/m:dependency", NS)
        }
        validation = dependencies["jakarta.validation-api"]
        self.assertEqual("true", validation.findtext("m:optional", namespaces=NS))
        self.assertNotEqual("true", dependencies["sqlapp-core"].findtext(
            "m:optional", namespaces=NS))

        metadata = json.loads((ROOT / "sqlapp-jdbc/build/publications/mavenJava/module.json")
                              .read_text(encoding="utf-8"))
        variants = {variant["name"]: variant for variant in metadata["variants"]}
        for base, feature in (("apiElements", "beanValidationApiElements"),
                              ("runtimeElements", "beanValidationRuntimeElements")):
            with self.subTest(variant=feature):
                self.assertEqual(variants[base]["files"], variants[feature]["files"])
                base_modules = {item["module"] for item in variants[base]["dependencies"]}
                feature_modules = {item["module"] for item in variants[feature]["dependencies"]}
                self.assertNotIn("jakarta.validation-api", base_modules)
                self.assertTrue(base_modules <= feature_modules)
                self.assertIn("jakarta.validation-api", feature_modules)
                self.assertEqual("sqlapp-jdbc-bean-validation",
                                 variants[feature]["capabilities"][0]["name"])

    def test_required_metadata(self):
        for module, publication in (
            ("sqlapp-gradle-plugin", "pluginMaven"),
            ("sqlapp-gradle-plugin", "sqlappPluginPluginMarkerMaven"),
            ("sqlapp-maven-plugin", "mavenJava"),
            ("sqlapp-core", "mavenJava"),
            ("sqlapp-core-databricks", "mavenJava"),
            ("sqlapp-bom", "mavenBom"),
        ):
            with self.subTest(module=module, publication=publication):
                document = pom(module, publication)
                for field in ("name", "description", "url", "licenses/license/name",
                              "licenses/license/url", "scm/url",
                              "developers/developer/id", "developers/developer/name"):
                    value = document.findtext("/".join("m:" + part for part in field.split("/")),
                                              namespaces=NS)
                    self.assertTrue(value and value.strip() and value != "null", field)
                for field in ("connection", "developerConnection"):
                    self.assertEqual("scm:git:https://github.com/sqlapp/sqlapp.git",
                                     document.findtext("m:scm/m:" + field, namespaces=NS))

    def test_bom_manages_all_published_modules_without_runtime_dependencies(self):
        document = pom("sqlapp-bom", "mavenBom")
        self.assertEqual("dev.sqlapp", document.findtext("m:groupId", namespaces=NS))
        self.assertEqual("sqlapp-bom", document.findtext("m:artifactId", namespaces=NS))
        self.assertEqual("pom", document.findtext("m:packaging", namespaces=NS))
        self.assertIsNone(document.find("m:dependencies", NS))
        version = document.findtext("m:version", namespaces=NS)
        properties = dict(line.split("=", 1) for line in
                          (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
                          if "=" in line)
        self.assertEqual(properties["version"], version)
        source = (ROOT / "build.gradle").read_text(encoding="utf-8")
        published = source.split("ext.mavenPublishedModules = [", 1)[1].split("]", 1)[0]
        expected = set(re.findall(r"':([^']+)'", published)) - {"sqlapp-bom"}
        self.assertTrue({"sqlapp-core", "sqlapp-core-postgres", "sqlapp-gradle-plugin"} <= expected)
        managed = document.findall("m:dependencyManagement/m:dependencies/m:dependency", NS)
        self.assertEqual(len(expected), len(managed))
        self.assertEqual(expected, {item.findtext("m:artifactId", namespaces=NS) for item in managed})
        for dependency in managed:
            self.assertEqual("dev.sqlapp", dependency.findtext("m:groupId", namespaces=NS))
            self.assertEqual(version, dependency.findtext("m:version", namespaces=NS))
        self.assertTrue(expected.isdisjoint({"sqlapp-core-dialect-test", "sqlapp-swing", "sqlapp-bom"}))

        metadata = json.loads((ROOT / "sqlapp-bom/build/publications/mavenBom/module.json")
                              .read_text(encoding="utf-8"))
        self.assertEqual({"apiElements", "runtimeElements"},
                         {variant["name"] for variant in metadata["variants"]})
        for variant in metadata["variants"]:
            self.assertEqual("platform", variant["attributes"]["org.gradle.category"])
            self.assertFalse(variant.get("files"))
            self.assertFalse(variant.get("dependencies"))
            constraints = variant["dependencyConstraints"]
            self.assertEqual(len(expected), len(constraints))
            self.assertEqual(expected, {item["module"] for item in constraints})
            for constraint in constraints:
                self.assertEqual("dev.sqlapp", constraint["group"])
                self.assertEqual(version, constraint["version"]["requires"])

    def test_maven_plugin_has_plugin_packaging(self):
        document = pom("sqlapp-maven-plugin", "mavenJava")
        self.assertEqual("maven-plugin", document.findtext("m:packaging", namespaces=NS))
        dependencies = {item.findtext("m:artifactId", namespaces=NS)
                        for item in document.findall("m:dependencies/m:dependency", NS)}
        self.assertIn("sqlapp-command", dependencies)
        self.assertNotIn("maven-plugin-api", dependencies)

    def test_marker_points_to_plugin(self):
        plugin = pom("sqlapp-gradle-plugin", "pluginMaven")
        marker = pom("sqlapp-gradle-plugin", "sqlappPluginPluginMarkerMaven")
        self.assertEqual("dev.sqlapp.db", marker.findtext("m:groupId", namespaces=NS))
        self.assertEqual("dev.sqlapp.db.gradle.plugin",
                         marker.findtext("m:artifactId", namespaces=NS))
        for field, expected in (("groupId", "dev.sqlapp"),
                                ("artifactId", "sqlapp-gradle-plugin")):
            self.assertEqual(expected, plugin.findtext("m:" + field, namespaces=NS))
        for field in ("groupId", "artifactId", "version"):
            self.assertEqual(plugin.findtext("m:" + field, namespaces=NS),
                             marker.findtext("m:dependencies/m:dependency/m:" + field,
                                             namespaces=NS))

    def test_bom_resolves_versionless_dependencies(self):
        version = pom("sqlapp-bom", "mavenBom").findtext("m:version", namespaces=NS)
        with tempfile.TemporaryDirectory(prefix="sqlapp-bom-check-") as temporary:
            fixture = Path(temporary)
            repository = fixture / "repository"
            target = repository / "dev/sqlapp/sqlapp-bom" / version
            target.mkdir(parents=True)
            publication = ROOT / "sqlapp-bom/build/publications/mavenBom"
            for source, suffix in (("pom-default.xml", "pom"), ("module.json", "module")):
                shutil.copyfile(publication / source, target / ("sqlapp-bom-" + version + "." + suffix))
            # Minimal module POMs isolate BOM resolution from unrelated third-party dependencies.
            for module in ("sqlapp-core", "sqlapp-core-postgres"):
                target = repository / "dev/sqlapp" / module / version
                target.mkdir(parents=True)
                (target / (module + "-" + version + ".pom")).write_text(
                    "<project><modelVersion>4.0.0</modelVersion><groupId>dev.sqlapp</groupId>"
                    "<artifactId>" + module + "</artifactId><version>" + version + "</version></project>",
                    encoding="utf-8")
            for mode, sources in (("pom", "mavenPom(); ignoreGradleMetadataRedirection()"),
                                  ("metadata", "gradleMetadata(); mavenPom()")):
                with self.subTest(mode=mode):
                    consumer = fixture / mode
                    consumer.mkdir()
                    (consumer / "settings.gradle").write_text(
                        "rootProject.name = 'bom-consumer'", encoding="utf-8")
                    (consumer / "build.gradle").write_text("""
plugins { id 'java' }
repositories { maven { url = uri('REPOSITORY'); metadataSources { SOURCES } } }
dependencies {
    implementation platform('dev.sqlapp:sqlapp-bom:VERSION')
    implementation 'dev.sqlapp:sqlapp-core'
    runtimeOnly 'dev.sqlapp:sqlapp-core-postgres'
}
tasks.register('verifyBomResolution') {
    doLast {
        def resolved = configurations.runtimeClasspath.incoming.resolutionResult.allComponents
            .findAll { it.id instanceof org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            .collectEntries { [(it.moduleVersion.name): it.moduleVersion.version] }
        assert resolved == ['sqlapp-bom':'VERSION', 'sqlapp-core':'VERSION',
                            'sqlapp-core-postgres':'VERSION'] : resolved
    }
}
""".replace("REPOSITORY", repository.as_uri()).replace("SOURCES", sources)
                       .replace("VERSION", version), encoding="utf-8")
                    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
                    command = [str(wrapper), "-p", str(consumer), "verifyBomResolution",
                               "--offline", "--console=plain"]
                    if os.name != "nt":
                        command.insert(0, "bash")
                    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE,
                                            stderr=subprocess.STDOUT, encoding="utf-8", errors="replace")
                    self.assertEqual(0, result.returncode, result.stdout)


if __name__ == "__main__":
    unittest.main()
