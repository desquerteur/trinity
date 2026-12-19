"""Offline JVM test of the actual recognizer and playback sources. No Android plugin or APK."""
import os
from pathlib import Path
import subprocess
import tempfile

here = Path(__file__).resolve().parent
src = here.parents[2] / "app/src/main/java/dev/trinity/voice"
cache = Path(os.getenv("GRADLE_USER_HOME", Path.home()/".gradle")) / "caches/modules-2/files-2.1"
java = str(Path(os.environ["JAVA_HOME"])/"bin/java") if "JAVA_HOME" in os.environ else "java"


def jar(group, artifact, version):
    matches = list((cache/group/artifact/version).glob(f"*/{artifact}-{version}.jar"))
    if len(matches) != 1:
        raise SystemExit(f"Need one cached {artifact}-{version}.jar")
    return str(matches[0])


kotlin = "org.jetbrains.kotlin"
libs = [jar(kotlin, "kotlin-stdlib", "2.3.10"),
        jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.10.2")]
compiler = libs + [jar(kotlin, "kotlin-" + name, "2.3.10")
                   for name in ("compiler-embeddable", "script-runtime", "daemon-embeddable")]
compiler += [jar(kotlin, "kotlin-reflect", "1.6.10"), jar("org.jetbrains", "annotations", "13.0")]
cmd = [java, "-XX:ActiveProcessorCount=1", "-XX:TieredStopAtLevel=1", "-Xmx480m", "-cp"]
sources = [src/name for name in ("AndroidStt.kt", "PiperTts.kt", "PlaybackBuffer.kt")]
with tempfile.TemporaryDirectory(prefix="trinity-voice-") as out:
    subprocess.run([*cmd, os.pathsep.join(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-reflect", "-no-stdlib", "-jvm-target", "17", "-classpath", os.pathsep.join(libs),
                    "-d", out, *sources, *sorted(here.glob("*.kt"))], check=True, timeout=720)
    subprocess.run([*cmd, os.pathsep.join([out, *libs]), "FixtureKt"], check=True, timeout=120)
