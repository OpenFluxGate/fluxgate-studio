"""Who can reach the ports of the stacks in this repository. No remote operations."""
import subprocess
import unittest
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]


def published_ports():
    # Only files in git count. What somebody adds for a computer of their own is up to them.
    names = subprocess.check_output(
        ["git", "ls-files", "-z", "--", ":(glob)docker-compose*.yml", ":(glob)docker/*.yml"], cwd=ROOT)
    for name in filter(None, names.decode().split("\0")):
        services = yaml.load((ROOT / name).read_text(), Loader=yaml.BaseLoader)["services"]
        for service, definition in services.items():
            for port in definition.get("ports", []):
                yield name, service, port


class ComposePortContracts(unittest.TestCase):
    def test_only_this_machine_can_reach_a_port(self):
        # The passwords of these stacks are public. Docker opens a port without an address to the whole network.
        files = set()
        for name, service, port in published_ports():
            files.add(name)
            with self.subTest(file=name, service=service, port=port):
                address = port.get("host_ip") if isinstance(port, dict) else port.split(":")[0]
                self.assertEqual(address, "127.0.0.1")
        self.assertLessEqual({"docker-compose.yml", "docker-compose.mcp.yml", "docker/key-cloak.yml"}, files)


if __name__ == "__main__":
    unittest.main()
