"""Run five synthetic peers through the production receiver on a local JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

test = Path(__file__).resolve().parent
repo = test.parents[1]
src = repo / "src/pro/veor/notes"
stubs = test.parent / "space-hub/stubs/android"
jar = Path(os.environ["ANDROID_JAR"])
if not jar.is_file():
    raise SystemExit("Set ANDROID_JAR to an Android SDK platform jar")
with tempfile.TemporaryDirectory(prefix="notes-peer-snapshots-") as work:
    cache = Path(work) / "no_backup"
    cache.mkdir()
    subprocess.run(
        ["javac", "--release", "8", "-encoding", "UTF-8", "-classpath", jar, "-d", work,
         stubs / "content/Context.java", stubs / "content/SharedPreferences.java", stubs / "util/AtomicFile.java",
         stubs / "media/MediaDataSource.java",
         src / "SpaceCode.java", src / "PdfReadLease.java", src / "PairedWebp.java", src / "PairedMp3.java", src / "PeerInertFile.java", src / "SpaceNotePhoto.java", src / "SpacePeerNotes.java", test / "ReceiverFixture.java"],
        check=True, timeout=60,
    )
    subprocess.run(
        ["java", "-classpath", work + os.pathsep + str(jar), "pro.veor.notes.ReceiverFixture", cache],
        check=True, timeout=60,
    )
