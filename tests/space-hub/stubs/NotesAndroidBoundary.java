package pro.veor.notes;

import android.content.Context;
import java.io.IOException;

// Only the Android scheduling and SQLite/network boundaries are absent from this offline JVM.
// A call into the fake journal must fail, never silently manufacture an acknowledgment.
final class NoteSync {
    static void changed(Context app) {}
    static void resume(Context app) {}
}

final class NoteSyncTransport {
    static final int CHUNK = 262144;

    static final class LinkFailure extends IOException {
        LinkFailure(String reason) { super(reason); }
    }
}

final class NotesLanJournal implements AutoCloseable {
    NotesLanJournal(Context app, String scope) {
        throw new AssertionError("Android Notes journal opened outside its instrumentation fixture");
    }

    byte[] request(byte[] data) throws IOException {
        throw new AssertionError("Android Notes journal used outside its instrumentation fixture");
    }

    @Override public void close() {}
}
