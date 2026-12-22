"""Check freshly generated publication POMs; see build-and-test.md.

Also generate :sqlapp-jdbc:generatePomFileForMavenJavaPublication and
:sqlapp-jdbc:generateMetadataFileForMavenJavaPublication for the optional feature check.
"""

from pathlib import Path
import json
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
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
            ("sqlapp-core", "mavenJava"),
            ("sqlapp-core-databricks", "mavenJava"),
        ):
            with self.subTest(module=module, publication=publication):
                document = pom(module, publication)
                for field in ("name", "description", "url", "licenses/license/name",
                              "licenses/license/url", "scm/url",
                              "developers/developer/id", "developers/developer/name"):
                    value = document.findtext("/".join("m:" + part for part in field.split("/")),
                                              namespaces=NS)
                    self.assertTrue(value and value.strip() and value != "null", field)

    def test_marker_points_to_plugin(self):
        plugin = pom("sqlapp-gradle-plugin", "pluginMaven")
        marker = pom("sqlapp-gradle-plugin", "sqlappPluginPluginMarkerMaven")
        self.assertEqual("com.sqlapp.db", marker.findtext("m:groupId", namespaces=NS))
        self.assertEqual("com.sqlapp.db.gradle.plugin",
                         marker.findtext("m:artifactId", namespaces=NS))
        for field, expected in (("groupId", "com.sqlapp"),
                                ("artifactId", "sqlapp-gradle-plugin")):
            self.assertEqual(expected, plugin.findtext("m:" + field, namespaces=NS))
        for field in ("groupId", "artifactId", "version"):
            self.assertEqual(plugin.findtext("m:" + field, namespaces=NS),
                             marker.findtext("m:dependencies/m:dependency/m:" + field,
                                             namespaces=NS))


if __name__ == "__main__":
    unittest.main()
