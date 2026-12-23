"""Check freshly generated relocation POMs; see build-and-test.md."""

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
MODULES = re.findall(r'^\s*nmcpAggregation\(project\(":([^"\n]+)"\)\)',
                     (ROOT / "build.gradle").read_text(encoding="utf-8"), re.MULTILINE)


def pom(module):
    return ET.parse(ROOT / module / "build/publications/relocation/pom-default.xml").getroot()


class PublicationPomTest(unittest.TestCase):
    def test_aggregation_contains_libraries_and_plugin(self):
        self.assertTrue({"sqlapp-core", "sqlapp-command", "sqlapp-gradle-plugin",
                         "sqlapp-core-postgres", "sqlapp-jdbc"} <= set(MODULES))
        self.assertEqual(len(MODULES), len(set(MODULES)))
        self.assertNotIn("sqlapp-core-dialect-test", MODULES)
        self.assertNotIn("sqlapp-swing", MODULES)

    def test_every_pom_relocates_the_same_artifact_to_dev_sqlapp(self):
        for module in MODULES:
            with self.subTest(module=module):
                document = pom(module)
                for field, expected in (("groupId", "com.sqlapp"), ("artifactId", module),
                                        ("version", "0.96.0"), ("packaging", "pom")):
                    self.assertEqual(expected, document.findtext("m:" + field, namespaces=NS))
                relocation = document.find("m:distributionManagement/m:relocation", NS)
                self.assertIsNotNone(relocation)
                for field, expected in (("groupId", "dev.sqlapp"), ("artifactId", module),
                                        ("version", "0.96.0")):
                    self.assertEqual(expected, relocation.findtext("m:" + field, namespaces=NS))
                message = relocation.findtext("m:message", namespaces=NS)
                for required in ("com.sqlapp", "dev.sqlapp", "Java 25",
                                 "com.sqlapp.db", "dev.sqlapp.db"):
                    self.assertIn(required, message)
                self.assertIsNone(document.find("m:dependencies", NS))
                self.assertIsNone(document.find("m:dependencyManagement", NS))
                source = (ROOT / module / "build/publications/relocation/pom-default.xml").read_text(
                    encoding="utf-8")
                self.assertNotIn("published-with-gradle-metadata", source)

    def test_required_central_metadata_is_retained(self):
        for module in MODULES:
            with self.subTest(module=module):
                document = pom(module)
                for field in ("name", "description", "url", "licenses/license/name",
                              "licenses/license/url", "scm/url",
                              "developers/developer/id", "developers/developer/name"):
                    value = document.findtext("/".join("m:" + part for part in field.split("/")),
                                              namespaces=NS)
                    self.assertTrue(value and value.strip() and value != "null", field)


if __name__ == "__main__":
    unittest.main()
