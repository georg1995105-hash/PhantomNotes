package pro.veor.notes;

/** Metering is an owner choice; the route itself belongs to Android. */
final class CloudNetworkPolicy {
    private CloudNetworkPolicy(){}
    static boolean cloudRouteAllowed(boolean internet,boolean captive,boolean unmetered,boolean notMetered){
        // Android's external Internet validation can fail independently of our cloud.
        // This is only permission to attempt the fixed-origin, TLS-verified Notes
        // cloud connection on Android's default route, not a bypass of a login
        // portal, Android's traffic restrictions, or the user's metering setting.
        return internet&&!captive&&(!unmetered||notMetered);
    }
    static <T> T selectJobRoute(T assigned,T appDefault,boolean defaultVpn){
        // Do not bind to a physical alternative behind the user's active VPN.
        // For ordinary connections require the assigned route to be the default.
        return assigned!=null&&appDefault!=null&&(defaultVpn||assigned.equals(appDefault))?appDefault:null;
    }
}
