"""Exercise the real Store.pruneEmpty SQL using an independent WAL writer.
Android-specific SQLite plumbing is covered by device tests, not this oracle."""
from pathlib import Path
import re
import sqlite3
import tempfile

source = (Path(__file__).resolve().parents[1] / "src/pro/veor/notes/Store.java").read_text()
method = source.split(" void pruneEmpty(", 1)[1].split("\n", 1)[0]
where = re.search(r'delete\("notes","([^"]+)"', method)[1]
param_expression = method.split('new String[]{',1)[1].split('}',1)[0]

def binds(snapshot):
    props = dict(zip(("id", "title", "body", "mono", "changed"), snapshot))
    keys = re.findall(r'(?:n\.(title|body|mono|changed)|(?<![\w.])id\b)', param_expression)
    assert where.count("?") == len(keys), (where, keys)
    return tuple(props[k or "id"] for k in keys)

with tempfile.TemporaryDirectory(prefix="notes-prune-host-") as d:
    main = sqlite3.connect(Path(d) / "notes.sqlite")
    main.executescript("PRAGMA journal_mode=WAL; CREATE TABLE notes(id INTEGER PRIMARY KEY, "
        "title TEXT NOT NULL, body TEXT NOT NULL, mono_ranges TEXT NOT NULL, changed INTEGER NOT NULL, "
        "protected_note INTEGER NOT NULL, pinned INTEGER NOT NULL); "
        "CREATE TABLE attachments(note INTEGER); CREATE TABLE voice_draft(note INTEGER);")
    other = sqlite3.connect(Path(d) / "notes.sqlite")
    snapshot = (1, " \t", "\n", "", 100)
    def reset():
        with main:
            for t in ("attachments", "voice_draft", "notes"):
                main.execute("DELETE FROM "+t)
            main.execute("INSERT INTO notes VALUES (?,?,?,?,?,0,0)", snapshot)
    def prune():
        with main:
            return main.execute("DELETE FROM notes WHERE "+where, binds(snapshot)).rowcount
    for mutation in ("UPDATE notes SET title='Новое имя', changed=101",
                     "UPDATE notes SET body='Не удалять текст', changed=101",
                     "UPDATE notes SET body='Текст при том же времени'",
                     "UPDATE notes SET mono_ranges='0:2'",
                     "UPDATE notes SET changed=101",
                     "UPDATE notes SET protected_note=1",
                     "UPDATE notes SET pinned=1",
                     "INSERT INTO attachments VALUES (1)",
                     "INSERT INTO voice_draft VALUES (1)"):
        reset()
        with other:
            other.execute(mutation)
        assert prune()==0 and main.execute("SELECT count(*) FROM notes").fetchone()==(1,), mutation
    reset()
    assert prune()==1
    print("PASS Store.pruneEmpty real SQL: fresh concurrent text/format/deletion identity/protection/attachment/voice mutations survive, unchanged whitespace-only blank is pruned.")
