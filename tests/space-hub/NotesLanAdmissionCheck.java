package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;

final class NotesLanAdmissionCheck {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        SharedPreferences prefs = new SharedPreferences();
        Context app = new Context() {
            @Override public SharedPreferences getSharedPreferences(String name, int flags) {
                return prefs;
            }
        };
        String group = SpaceCode.fresh(), owner = SpaceCode.id();
        prefs.edit().putString("code", group).putBoolean("on", true).commit();
        check(NotesLanInvite.current(app) == null, "existing file membership granted Notes access");
        NotesLanInvite invite = NotesLanInvite.prepare(app, group, owner);
        check(NotesLanInvite.current(app) == null, "preparing an invitation granted Notes access");
        NotesLanInvite decoded = NotesLanInvite.parse(invite.text());
        check(decoded.owner.equals(owner) && decoded.group.text.equals(group) &&
                !decoded.notes.text.equals(group), "invitation does not bind the independent scope to its owner");
        NotesLanInvite other = NotesLanInvite.parse(NotesLanInvite.PREFIX + SpaceCode.fresh() + ":" +
                SpaceCode.id() + ":" + SpaceCode.fresh());
        check(!NotesLanInvite.accept(app, other) && NotesLanInvite.current(app) == null,
                "a different file group could grant Notes access");
        check(NotesLanInvite.accept(app, invite) && NotesLanInvite.current(app).scope().equals(invite.scope()),
                "the explicit invitation was not persisted");
        check(!NotesLanInvite.accept(app, other) && NotesLanInvite.current(app).scope().equals(invite.scope()),
                "an unrelated invite replaced the active journal");
        NotesLanInvite.leave(app);
        check(NotesLanInvite.current(app) == null, "leaving did not revoke the Notes invitation");
        check(group.equals(prefs.getString("code", "")), "leaving changed the existing files group");
        prefs.edit().remove(NotesRecoveryGuard.CHOICE).putString("notes-local-invitation-v1",invite.text()).commit();
        check(NotesRecoveryGuard.needsChoice(app) && NotesRecoveryGuard.blocksNetwork(app), "old LAN pairing opened before choice");
        check(NotesLanInvite.savedForRecovery(app).scope().equals(invite.scope()), "frozen account lost read-only journal scope");
        check(!NotesLanInvite.accept(app,invite), "pairing unexpectedly unlocked a paused account");
        check(NotesRecoveryGuard.keepOffline(app)&&NotesRecoveryGuard.blocksNetwork(app)&&!NotesRecoveryGuard.needsChoice(app), "offline choice re-enabled a network");
        check(NotesRecoveryGuard.continueExchange(app)&&!NotesRecoveryGuard.blocksNetwork(app), "explicit continuation failed");
        check(NotesLanInvite.current(app).scope().equals(invite.scope()), "continuing lost trusted room");
        prefs.edit().remove(NotesRecoveryGuard.CHOICE).remove("notes-local-invitation-v1").putString("notes-sync-scope-v1","synthetic-existing-WSS").commit();
        check(NotesRecoveryGuard.needsChoice(app)&&NotesRecoveryGuard.blocksNetwork(app), "old WSS pairing opened before choice");
        System.out.println("PASS first-launch pause for existing LAN/WSS; journal scope retained; explicit continuation only");

        System.out.println("PASS Notes LAN admission: old files only, explicit scoped QR, reject another group, leave preserves files");
    }
}
