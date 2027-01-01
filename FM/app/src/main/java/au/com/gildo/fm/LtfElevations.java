package au.com.gildo.fm;

/** Each simulation estimate varies one height, keeping the other two at their saved values. */
record LtfElevations(double pivot,double landmark,double target) {
    static final LtfElevations UNKNOWN=new LtfElevations(Double.NaN,Double.NaN,Double.NaN);

    LtfElevations estimates(GoTo.Reference ref,int count,int cpr,double landmarkRange,double targetRange) {
        if(cpr<=0 || !(targetRange>0) || !Double.isFinite(targetRange)) return UNKNOWN;
        double measured;
        try { measured=TargetElevationCheck.height(ref,count,cpr,targetRange); }
        catch(IllegalArgumentException invalid) { return UNKNOWN; }
        if(!(landmarkRange>=.1) || !Double.isFinite(landmarkRange) || !Double.isFinite(target))
            return new LtfElevations(Double.NaN,Double.NaN,measured);
        double delta=Math.toRadians(TargetElevationCheck.relativeTilt(ref,count,cpr));
        double landmarkAngle=Math.atan2(target-pivot,targetRange)-delta;
        double inferredLandmark=Math.abs(landmarkAngle)<Math.PI/2
            ?pivot+landmarkRange*Math.tan(landmarkAngle):Double.NaN;
        return new LtfElevations(inferredPivot(landmarkRange,targetRange,delta),inferredLandmark,measured);
    }

    private double inferredPivot(double b,double r,double delta) {
        // A changed pivot changes both sight lines. For h = pivot - landmark and d = target - landmark,
        // atan2(d-h,r) - atan2(-h,b) = delta. Cross-multiply the angle difference to solve for h.
        double d=target-landmark;
        double a=Math.sin(delta), cos=Math.cos(delta);
        double linear=-d*a-(r-b)*cos, constant=b*(r*a-d*cos);
        if(Math.abs(a)<1e-14) {
            if(Math.abs(linear)<1e-9) return Double.NaN;
            return checked(-constant/linear,b,r,delta);
        }
        double discriminant=linear*linear-4*a*constant;
        if(!(discriminant>0)) return Double.NaN;
        // Stable quadratic roots. Reject a supplementary angle or an indeterminate tie.
        double q=-.5*(linear+Math.copySign(Math.sqrt(discriminant),linear));
        double p1=checked(q/a,b,r,delta), p2=checked(constant/q,b,r,delta);
        if(!Double.isFinite(p1)) return p2;
        if(!Double.isFinite(p2)) return p1;
        double diff=Math.abs(p1-pivot)-Math.abs(p2-pivot);
        if(Math.abs(diff)<1e-8) return Double.NaN;
        return diff<0?p1:p2;
    }

    private double checked(double h,double b,double r,double delta) {
        double p=landmark+h;
        double angle=Math.atan2(target-p,r)-Math.atan2(landmark-p,b);
        return Double.isFinite(p) && Math.abs(angle-delta)<1e-8?p:Double.NaN;
    }
}
