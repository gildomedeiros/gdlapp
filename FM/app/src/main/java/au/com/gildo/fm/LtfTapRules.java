package au.com.gildo.fm;

/** S02 state for one armed path. All distances are metres perpendicular to the indicated line. */
final class LtfTapRules {
    enum Rule {
        S, M1, M2, M3, M4, M5, X;
        boolean needsAim() { return this==M1 || this==M2 || this==M3; }
    }
    enum Action { WAIT, UPDATE_REFERENCE, TAKEOFF }
    record Step(Action action,Gpf.Fix reference,double progress,double range,double previousRange,
                double referenceRange,boolean inward,boolean crossed) {}
    private static final double EPS=1e-6;
    private final GoTo.Point pivot;
    final LtfRulePair.Settings settings;
    final int side;
    private Gpf.Fix reference;
    private boolean crossed;

    LtfTapRules(GoTo.Point pivot,LtfRulePair.Settings settings,int side,Gpf.Fix start) {
        this.pivot=pivot;
        this.settings=settings;
        this.side=side;
        reference=start;
    }

    private double range(Gpf.Fix fix) {
        var p=fix.raw();
        return Geo.distance(pivot.lat(),pivot.lon(),p.lat(),p.lon());
    }

    private double bearing(Gpf.Fix fix) {
        var p=fix.raw();
        return Geo.bearing(pivot.lat(),pivot.lon(),p.lat(),p.lon());
    }

    private double offset(Gpf.Fix fix,double range,double line) {
        return side*range*Math.sin(Math.toRadians(Geo.delta(bearing(fix),line)));
    }

    Step evaluate(Gpf.Fix fix,Gpf.Fix previous,double heldAim,double threshold) {
        Rule rule=settings.rule();
        Gpf.Fix ref=rule==Rule.M4?previous:reference;
        double now=range(fix), prior=range(previous), saved=range(ref);
        boolean inward=now<prior-EPS;
        boolean update=false, eligible=true;
        double progress;
        switch(rule) {
            case S -> {
                progress=offset(fix,now,bearing(ref));
                update=now>saved+EPS;
            }
            case M5, X -> {
                // Positive is the return side. A new extreme moves the reference even under R2.
                progress=offset(fix,now,bearing(ref));
                update=progress < -EPS;
            }
            case M4 -> progress=offset(fix,now,bearing(previous));
            case M1, M2, M3 -> {
                if(!Double.isFinite(heldAim)) throw new IllegalStateException("Missing held pan heading");
                double current=offset(fix,now,heldAim);
                double last=offset(previous,prior,heldAim);
                if(last<=EPS && current>EPS) crossed=true;
                eligible=current>last+EPS && (rule!=Rule.M3 || crossed);
                progress=current;
                if(rule==Rule.M1) {
                    progress-=offset(ref,saved,heldAim);
                    update=progress < -EPS;
                }
            }
            default -> throw new AssertionError(rule);
        }
        // Keep the legacy S comparison. Allow GPS projection round-off at new rule boundaries.
        boolean enough=rule==Rule.S?progress>=threshold:progress>0 && progress+1e-8>=threshold;
        Action action=Action.WAIT;
        if(update) {
            reference=fix;
            action=Action.UPDATE_REFERENCE;
        } else if(eligible && enough && (!settings.closerOnly() || inward)) {
            action=Action.TAKEOFF;
        }
        return new Step(action,ref,progress,now,prior,saved,inward,crossed);
    }
}
