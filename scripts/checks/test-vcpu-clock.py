"""Run with python3 scripts/checks/test-vcpu-clock.py."""
import runpy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase, main

sample = runpy.run_path(str(Path(__file__).with_name("vcpu-clock.py")))["sample"]


class VcpuClockTest(TestCase):
    def test_moves_and_permissions(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            thread = root / "19"
            thread.mkdir()
            (thread / "status").write_text("Cpus_allowed_list:\t0-7\n")
            stat = thread / "stat"
            for cpu in (0, 7):
                stat.write_text("19 (CPU 0/GZVM) S " + "0 " * 35 + str(cpu) + " 99")
                self.assertEqual(sample(thread, root), (0, cpu, "0-7", None, None))
                policy = root / f"cpu{cpu}/cpufreq"
                policy.mkdir(parents=True)
                (policy / "cpuinfo_max_freq").write_text("3730000")
                (policy / "scaling_cur_freq").write_text("invalid")
                self.assertEqual(sample(thread, root), (0, cpu, "0-7", None, 3730000))
                (policy / "scaling_cur_freq").write_text("1200000\n")
                self.assertEqual(sample(thread, root), (0, cpu, "0-7", 1200000, 3730000))
            for content in ("19 (worker x) S", "19 (CPU 0/GZVM) S"):
                stat.write_text(content)
                self.assertIsNone(sample(thread, root))
            stat.unlink()
            self.assertIsNone(sample(thread, root))


if __name__ == "__main__":
    main()
