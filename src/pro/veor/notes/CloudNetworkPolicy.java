package pro.veor.notes;

/** Metering is an owner choice; the route itself belongs to Android. */
final class CloudNetworkPolicy {
    private CloudNetworkPolicy(){}
    static boolean internetAllowed(boolean vpn,boolean internet,boolean validated,boolean captive,
                                   boolean unmetered,boolean notMetered){
        // A user-selected VPN might not pass Android's public validation probe.
        // Our fixed-origin HTTPS channel still authenticates the server.
        // Generic unvalidated Internet and captive portals stay ineligible.
        return internet&&!captive&&(validated||vpn)&&(!unmetered||notMetered);
    }
    static <T> T selectJobRoute(T assigned,T appDefault,boolean defaultVpn){
        // Do not bind to a physical alternative behind the user's active VPN.
        // For ordinary connections require the assigned route to be the default.
        return assigned!=null&&appDefault!=null&&(defaultVpn||assigned.equals(appDefault))?appDefault:null;
    }
}
