import json
from pathlib import Path
import subprocess
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


class ReleaseVersionContracts(unittest.TestCase):
    def test_versions_and_core_dependency(self):
        pom = ET.parse(ROOT / "fluxgate-studio-admin-api/pom.xml").getroot()
        package = json.loads((ROOT / "fluxgate-studio-ui-nextjs/package.json").read_text())
        lock = json.loads((ROOT / "fluxgate-studio-ui-nextjs/package-lock.json").read_text())
        version = pom.find("m:version", NS).text
        self.assertEqual(version, "0.7.1")
        self.assertEqual([package["version"], lock["version"], lock["packages"][""]["version"]], [version] * 3)
        self.assertEqual(pom.find("m:properties/m:fluxgate.version", NS).text, "0.7.0")
        # The MCP server is released with the rest. Between two releases it carries the next version as a snapshot.
        server = ET.parse(ROOT / "fluxgate-studio-mcp/pom.xml").getroot().find("m:version", NS).text
        if "## Unreleased" not in (ROOT / "CHANGELOG.md").read_text():
            self.assertEqual(server, version, "the MCP server still has its snapshot version")
        elif server != version:
            self.assertRegex(server, "-SNAPSHOT$")

    def test_instruction_and_local_state_export_exclusions(self):
        names = ["AGENTS.md", "CLAUDE.md", "fluxgate-studio-ui-nextjs/AGENTS.md",
                 "fluxgate-studio-ui-nextjs/CLAUDE.md", ".omc/state.json", ".claude/settings.json",
                 "nested/.omc/state.json", "nested/.claude/settings.json", ".codex/config.toml",
                 ".idea/workspace.xml", "nested/.idea/workspace.xml", ".vscode/settings.json",
                 ".DS_Store", "nested/.DS_Store", ".env.local", "nested/.env.production.local"]
        result = subprocess.check_output(["git", "check-attr", "--stdin", "export-ignore"],
                                         input=("\n".join(names) + "\n").encode(), cwd=ROOT).decode().splitlines()
        self.assertEqual(result, [name + ": export-ignore: set" for name in names])

    def test_instruction_and_editor_files_are_not_tracked(self):
        tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")
        forbidden = [path for path in tracked if Path(path).name in {"AGENTS.md", "CLAUDE.md"}
                     or {".idea", ".vscode", ".omc", ".claude", ".codex"}.intersection(Path(path).parts)]
        self.assertEqual(forbidden, [])
        paths = ["fluxgate-studio-ui-nextjs/AGENTS.md", "fluxgate-studio-ui-nextjs/CLAUDE.md",
                 ".idea/compiler.xml", ".idea/misc.xml", ".idea/workspace.xml"]
        result = subprocess.check_output(["git", "check-ignore", "--no-index", "--stdin"],
                                         input=("\n".join(paths) + "\n").encode(), cwd=ROOT).decode().splitlines()
        self.assertEqual(result, paths)


if __name__ == "__main__":
    unittest.main()
