package jodoo.host;

import jodoo.core.release.Release;

/** Build-time utility exposing the Java release identity and validating release tags. */
public final class ReleaseInfo {
    private ReleaseInfo() {}

    public static void main(String[] args) {
        if (args.length == 2 && "--tag".equals(args[0])) {
            if (!Release.tag().equals(args[1])) {
                System.err.println("tag " + args[1] + " does not match " + Release.tag());
                System.exit(1);
            }
            System.out.println("release " + Release.VERSION + " (" + Release.EDITION
                    + ") verified for " + args[1]);
            return;
        }
        if (args.length > 0) {
            System.err.println("usage: java -cp out jodoo.host.ReleaseInfo [--tag vX.Y.Z]");
            System.exit(1);
        }
        System.out.println("product=" + Release.PRODUCT);
        System.out.println("edition=" + Release.EDITION);
        System.out.println("version=" + Release.VERSION);
        System.out.println("version_info=" + Release.VERSION_INFO);
        System.out.println("serie=" + Release.SERIE);
        System.out.println("major_version=" + Release.MAJOR_VERSION);
        System.out.println("codename=" + Release.CODENAME);
    }
}
