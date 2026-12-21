package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;

/** An existing sync room is held before the first network callback after the recovery update. */
final class NotesRecoveryGuard {
    static final String CHOICE = "notes-recovery-choice-v1";
    static final String CONTINUE = "continue";
    private static final String OFFLINE = "offline";

    private NotesRecoveryGuard() {}

    static boolean blocksNetwork(Context app) {
        SharedPreferences p = prefs(app);
        String choice = p.getString(CHOICE, "");
        if (CONTINUE.equals(choice)) return false;
        if (OFFLINE.equals(choice)) return true;
        return !p.getString("notes-local-invitation-v1", "").isEmpty()
                || !p.getString("notes-sync-scope-v1", "").isEmpty();
    }

    static boolean needsChoice(Context app) {
        return blocksNetwork(app) && !OFFLINE.equals(prefs(app).getString(CHOICE, ""));
    }

    static boolean keepOffline(Context app) { return write(app, OFFLINE); }

    static boolean continueExchange(Context app) { return write(app, CONTINUE); }

    private static boolean write(Context app, String choice) {
        SharedPreferences p = prefs(app);
        // SharedPreferences can update memory even on a failed disk write; never reopen network then.
        if (p.edit().putString(CHOICE,choice).commit()) return true;
        p.edit().putString(CHOICE,OFFLINE).apply();
        return false;
    }

    static SharedPreferences prefs(Context app) {
        return app.getSharedPreferences("space-v1", Context.MODE_PRIVATE);
    }
}
