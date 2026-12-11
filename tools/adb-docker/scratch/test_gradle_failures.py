#!/usr/bin/env python3
"""Local test: ci_report.py gradle-summary turns Gradle failures into ::error annotations."""
import os
import subprocess
import sys
import tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
LOG = """> Task :app:compileDebugKotlin FAILED
e: file:///ws/android/app/src/main/java/a/B.kt:12:5 Unresolved reference 'foo'.
e: file:///ws/android/app/src/main/java/a/C.kt:3:1 Return type mismatch.

RouteLossDetectorTest > pausesNow FAILED
    java.lang.AssertionError: expected:<PauseNow> but was:<KeepRecording>

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:compileDebugKotlin'.
> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers$GradleKotlinCompilerWorkAction
   > Compilation error. See log for more details

* Try:
> Run with --info.

BUILD FAILED in 53s
88 actionable tasks: 57 executed, 31 from cache
"""
with tempfile.NamedTemporaryFile("w", suffix=".log", delete=False) as fh:
    fh.write(LOG)
env = dict(os.environ, GITHUB_WORKSPACE="/ws")
out = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "ci_report.py"), "gradle-summary", fh.name],
                     capture_output=True, text=True, env=env).stdout
print(out)
expect = ["file=android/app/src/main/java/a/B.kt,line=12", "Unresolved reference",
          "RouteLossDetectorTest.pausesNow", "Execution failed for task ':app:compileDebugKotlin'",
          "BUILD FAILED in 53s"]
missing = [e for e in expect if e not in out]
print("PASS" if not missing else f"FAIL missing {missing}")
os.unlink(fh.name)
