package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;

final class NotesLanInvite {
    static final String PREFIX = "NOTES2:";
    private static final String SAVED = "notes-local-invitation-v1";
    final SpaceCode group, notes;
    final String owner;
    private NotesLanInvite(SpaceCode group, SpaceCode notes, String owner) {
        this.group = group; this.notes = notes; this.owner = owner;
    }

    static NotesLanInvite parse(String text) {
        if (text == null || !text.startsWith(PREFIX) || text.length() != PREFIX.length()+26+1+32+1+26) throw new IllegalArgumentException();
        String[] parts = text.substring(PREFIX.length()).split(":", -1);
        if (parts.length != 3 || !parts[1].matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        SpaceCode local = new SpaceCode(parts[0]), capability = new SpaceCode(parts[2]);
        if (!local.host.isEmpty() || !capability.host.isEmpty() || local.text.equals(capability.text) ||
                !local.text.equals(parts[0]) || !capability.text.equals(parts[2])) throw new IllegalArgumentException();
        return new NotesLanInvite(local,capability,parts[1]);
    }

    String text() { return PREFIX+group.text+":"+owner+":"+notes.text; }
    String scope() { return notes.proof("notes-sync-scope-v1:lan:"+owner); }

    static NotesLanInvite current(Context context) {
        SharedPreferences p = prefs(context);
        if (!SpaceLocalRelease.lanAllowed(p)) return null;
        return savedForRecovery(context);
    }

    static boolean hasSavedBinding(Context context) { return !prefs(context).getString(SAVED,"").isEmpty(); }

    static NotesLanInvite savedForRecovery(Context context) {
        SharedPreferences p = prefs(context);
        try {
            NotesLanInvite invite = parse(p.getString(SAVED,""));
            return invite.group.text.equals(p.getString("code","")) ? invite : null;
        } catch (IllegalArgumentException dismissed) { return null; }
    }

    static NotesLanInvite prepare(Context context, String group, String owner) {
        NotesLanInvite current = current(context);
        if (current != null) {
            if (!current.group.text.equals(group)) throw new IllegalArgumentException();
            return current;
        }
        return parse(PREFIX+new SpaceCode(group).text+":"+owner+":"+SpaceCode.fresh());
    }

    static boolean accept(Context context, NotesLanInvite invite) {
        SharedPreferences p = prefs(context);
        // Joining a different file group must go through its original explicit pairing.
        if (NotesRecoveryGuard.blocksNetwork(context) || !invite.group.text.equals(p.getString("code","")) || !SpaceLocalRelease.lanAllowed(p)) return false;
        NotesLanInvite existing = current(context);
        // Never replace a live notes journal just by scanning a different owner's QR.
        if (existing != null && !existing.text().equals(invite.text())) return false;
        if (existing == null && !p.edit().putString(NotesRecoveryGuard.CHOICE, NotesRecoveryGuard.CONTINUE)
                .putString(SAVED,invite.text()).remove("notes-sync-status-v1").commit()) {
            p.edit().remove(SAVED).apply();
            return false;
        }
        NoteSync.resume(context);
        return true;
    }

    static void leave(Context context) {
        prefs(context).edit().remove(SAVED).apply();
    }
    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("space-v1",Context.MODE_PRIVATE);
    }
}
