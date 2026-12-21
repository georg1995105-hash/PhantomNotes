"""Offline JVM checks for Notes SpaceHub. No ports, app credentials or real files."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parent
src = root.parents[1] / "src/pro/veor/notes"
jar = Path(os.environ["ANDROID_JAR"])
if not jar.is_file():
    raise SystemExit("Set ANDROID_JAR to an Android SDK API 35 platform jar")
classes = ("SpaceAuto", "SpaceUiCatalog", "SpaceHub", "SpaceOffline", "SpaceTrash", "SpaceCode", "SpaceCatalog", "SpaceFile", "SpaceFiles", "BoundedSourceRead", "SpaceCloudCatalog", "SpaceLocalRelease", "SpacePeerNames", "PdfReadLease", "PairedWebp", "PairedMp3", "PeerInertFile", "SpaceNotePhoto", "SpacePeerNotes", "SpaceLibrary", "SpaceLocal", "SpaceExportProvider", "UpdatePolicy", "UpdateLookup")
with tempfile.TemporaryDirectory(prefix="notes-space-hub-") as out:
    subprocess.run(
        ["javac", "--release", "8", "-encoding", "UTF-8", "-classpath", jar, "-d", out, root.parent / "SpaceGalleryTest.java", root.parent / "UpdateLookupTest.java",
         *sorted(root.rglob("*.java")), *(src / (name + ".java") for name in classes)],
        check=True, timeout=60)
    subprocess.run(["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.UpdateLookupTest"],check=True,timeout=40)
    subprocess.run(["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceLocalAutoShareCheck"],check=True,timeout=40)
    subprocess.run(["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceWavCapabilityCheck"],cwd=out,check=True,timeout=40)
    subprocess.run(["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceNotesResumeCheck", out],cwd=out,check=True,timeout=20)
    subprocess.run(
        ["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceHubCheck"],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceOfflineCheck", out],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-ea", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceGalleryTest"],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-ea", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceCloudHubCheck"],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-ea", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceCloudColdScanCheck", out],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-ea", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceLegacyStorageCheck", out],
        check=True, timeout=40)
    subprocess.run(
        ["java", "-ea", "-classpath", out + os.pathsep + str(jar), "pro.veor.notes.SpaceLocalReleaseCheck", out],
        check=True, timeout=40)
