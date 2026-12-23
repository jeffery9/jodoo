package jodoo.core.bdd;

import jodoo.core.orm.XmlIds;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/xmlid.feature. */
public class XmlidBddTest {
    @Test("Given a partner P1; when I register base.partner_p1; then env.ref and externalId resolve it")
    public void xmlidRegisterAndResolve() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        eq(r.env().ref("base.partner_p1").resId(), pid);
        eq(XmlIds.externalId(r.env(), "res.partner", pid), "base.partner_p1");
    }

    @Test("Given a registered xmlid; when I register it again for the same record; then upsert keeps generation")
    public void xmlidIdempotent() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        eq(r.mgr().generation(), 1L);
        eq(r.env().ref("base.partner_p1").resId(), pid);
    }

    @Test("Given P1 and P2; when I register a non-noupdate xmlid for P2; then the xmlid retargets")
    public void xmlidRegisterRetargetsNonNoupdate() throws Exception {
        Fixtures.Runtime r = meta();
        int p1 = Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p1, false);
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p2, false);
        eq(r.env().ref("base.partner_p1").resId(), p2);
    }

    @Test("Given a noupdate xmlid; when I attempt to retarget it; then noupdate protection rejects")
    public void xmlidNoupdateProtection() throws Exception {
        Fixtures.Runtime r = meta();
        int p1 = Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p1, true);
        Throwable err = throwsOf(IllegalStateException.class,
                () -> XmlIds.register(r.env(), "base.partner_p1", "res.partner", p2, false));
        isTrue(err.getMessage().contains("noupdate"));
        eq(r.env().ref("base.partner_p1").resId(), p1);
    }
}
