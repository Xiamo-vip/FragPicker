"""Actual Compose model/PowerShell tests, with throwaway fake credentials, no daemon.

python Deploy/test_deployment.py --compose ABSOLUTE_COMPOSE_EXE [--root WORKSPACE]
Only config commands run; never build/up/down, database or cloud calls.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
COMPOSE = None


class DeploymentTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="fragpicker-compose-test-")
        self.addCleanup(self.tmp.cleanup)
        self.deploy = Path(self.tmp.name) / "Deploy"
        self.deploy.mkdir()
        for name in ("compose.yaml", "compose.fresh.yaml", "application.env.example",
                     "New-Deployment.ps1", "Deployment.ps1"):
            source = ROOT / "Deploy" / name
            self.assertTrue(source.is_file(), "DEPLOYMENT_FILE_MISSING: " + name)
            shutil.copyfile(source, self.deploy / name)
        shutil.copyfile(self.deploy / "application.env.example", self.deploy / ".env.application")
        self.env_file = self.deploy / ".env.test"
        self.env_file.write_text("DB_URL='jdbc:mysql://db:3306/fragpicker?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'\n"
                                 "DB_USERNAME=fragpicker\nDB_PASSWORD=not-a-real-password\n"
                                 "MYSQL_ROOT_PASSWORD=not-a-real-root-password\n"
                                 "JWT_SIGNING_KEY=" + "YQ==" * 16 + "\nMEDIA_WORKER_TOKEN=fake-internal-token\n", encoding="utf-8")
        (self.deploy / "models").mkdir()
        # No inherited application/Compose variables or actual credentials enter test interpolation.
        self.env = {k: v for k, v in os.environ.items() if k.upper() in
                    {"PATH", "PATHEXT", "SYSTEMROOT", "SYSTEMDRIVE", "PROGRAMDATA", "COMSPEC", "WINDIR",
                     "TEMP", "TMP", "USERPROFILE", "HOME", "APPDATA", "LOCALAPPDATA"}}

    def command(self, *args):
        return subprocess.run(args, text=True, encoding="utf-8", capture_output=True, env=self.env,
                              cwd=self.deploy, timeout=60)

    def config(self, fresh=False, good=True):
        args = [COMPOSE, "--project-directory", str(self.deploy), "--project-name", "fragpicker-test",
                "--env-file", str(self.env_file), "-f", str(self.deploy / "compose.yaml")]
        if fresh:
            args += ["-f", str(self.deploy / "compose.fresh.yaml")]
        result = self.command(*args, "config", "--format", "json")
        if not good:
            self.assertNotEqual(0, result.returncode)
            return result
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)

    def test_external_database_is_not_created(self):
        model = self.config()
        self.assertEqual({"api", "media"}, set(model["services"]))
        self.assertNotIn("mysql-data", model["volumes"])
        self.assertNotIn("db", model["services"]["api"]["depends_on"])

    def test_fresh_uses_persistent_unpublished_database(self):
        model = self.config(True)
        db = model["services"]["db"]
        self.assertNotIn("ports", db)
        self.assertEqual("/var/lib/mysql", db["volumes"][0]["target"])
        self.assertEqual("volume", db["volumes"][0]["type"])
        self.assertEqual("service_healthy", model["services"]["api"]["depends_on"]["db"]["condition"])
        self.assertIn("SELECT 1", db["healthcheck"]["test"][1])

    def test_media_private_and_single_cpu_worker(self):
        model = self.config()
        media = model["services"]["media"]
        self.assertNotIn("ports", media)
        self.assertTrue(media["volumes"][0]["read_only"])
        # Compose's normalized JSON omits false values; absent here means false.
        self.assertFalse(media["volumes"][0]["bind"].get("create_host_path", False))
        self.assertNotIn("gpus", media)
        self.assertIn('"--workers", "1"', (ROOT / "MediaWorker/Dockerfile").read_text())
        self.assertIn("401", media["healthcheck"]["test"][-1])
        compile(media["healthcheck"]["test"][-1], "<media-healthcheck>", "exec")

    def test_api_loopback_persistent_non_bootstrap(self):
        api = self.config()["services"]["api"]
        self.assertEqual("127.0.0.1", api["ports"][0]["host_ip"])
        self.assertEqual("database", api["environment"]["SPRING_PROFILES_ACTIVE"])
        self.assertEqual("/app/.fragpicker-runtime", api["volumes"][0]["target"])
        self.assertIn("/actuator/health/readiness", api["healthcheck"]["test"][-1])
        self.assertEqual("service_healthy", api["depends_on"]["media"]["condition"])

    def test_boot_has_no_paid_workers(self):
        env = self.config()["services"]["api"]["environment"]
        for key in ("AI_CHAT_ENABLED", "TINGWU_ENABLED", "KNOWLEDGE_ENRICHMENT_ENABLED", "INGESTION_WORKER_ENABLED",
                    "DIGEST_WORKER_ENABLED", "DIGEST_SCHEDULE_ENABLED", "ACTION_AI_ENABLED", "FEYNMAN_GENERATION_ENABLED"):
            self.assertEqual("false", env[key], key)

    def test_missing_secrets_fail_without_dump(self):
        self.env_file.write_text(self.env_file.read_text().replace("DB_URL='jdbc:mysql://db:3306/fragpicker?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'", "DB_URL="), encoding="utf-8")
        result = self.config(good=False)
        self.assertIn("DB_URL", result.stderr)
        self.assertNotIn("fake-internal-token", result.stdout)

    def test_raw_application_values_are_not_interpolated(self):
        with (self.deploy / ".env.application").open("a", encoding="utf-8") as f:
            f.write("AI_CHAT_API_KEY=literal-$NOT_AN_ENV_VAR-#suffix\n")
        # config emits dollar escaping for a replayable Compose model, not container inspect.
        self.assertEqual("literal-$$NOT_AN_ENV_VAR-#suffix", self.config()["services"]["api"]["environment"]["AI_CHAT_API_KEY"])

    def test_dockerfiles_whitelist_no_host_build_or_secret_copy(self):
        for folder in ("Server", "MediaWorker"):
            text = (ROOT / folder / "Dockerfile").read_text()
            self.assertNotIn("COPY . ", text)
            self.assertNotIn("COPY target", text)
            self.assertIn("USER 10001:10001", text)
            self.assertTrue((ROOT / folder / ".dockerignore").read_text().startswith("**\n"))
        self.assertIn("**/application-local.yml", (ROOT / "Server/.dockerignore").read_text())

    def init(self, mode):
        return self.command("pwsh", "-NoProfile", "-File", str(self.deploy / "New-Deployment.ps1"), "-Mode", mode)

    def manage(self, mode):
        return self.command("pwsh", "-NoProfile", "-File", str(self.deploy / "Deployment.ps1"),
                            "-Mode", mode, "-Action", "Config", "-ComposeExecutable", COMPOSE)

    def test_windows_init_and_real_compose_config(self):
        result = self.init("Fresh")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("secrets=NOT_PRINTED", result.stdout)
        result = self.manage("Fresh")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("COMPOSE_CONFIG_OK runtime=NOT_TESTED", result.stdout)

    def test_windows_init_never_overwrites(self):
        self.assertEqual(0, self.init("Fresh").returncode)
        before = (self.deploy / ".env.fresh").read_bytes()
        result = self.init("Fresh")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(before, (self.deploy / ".env.fresh").read_bytes())

    def test_windows_existing_requires_explicit_database(self):
        self.assertEqual(0, self.init("Existing").returncode)
        self.assertNotEqual(0, self.manage("Existing").returncode)

    def test_fresh_rejects_ambient_remote_database(self):
        self.assertEqual(0, self.init("Fresh").returncode)
        self.env["DB_URL"] = "jdbc:mysql://example.invalid:3306/production"
        result = self.manage("Fresh")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("isolated db service", result.stderr)

    def test_down_does_not_delete_volumes(self):
        text = (self.deploy / "Deployment.ps1").read_text()
        self.assertIn("down --timeout 60", text)
        self.assertNotIn("down --volumes", text)
        self.assertNotIn("down -v", text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--compose", required=True)
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args()
    ROOT = args.root.resolve()
    COMPOSE = str(Path(args.compose).resolve(strict=True))
    unittest.main(argv=[sys.argv[0]], verbosity=2)
