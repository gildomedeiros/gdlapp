package dji.v5.ux.sample.showcase.defaultlayout.aiming;

import java.nio.file.Files;
import java.nio.file.Path;
import dji.v5.ux.sample.showcase.defaultlayout.aiming.Vt410Test.Pilot;

/** Production gesture, planner and command checks. The simulated aircraft follows submitted
 * velocities exactly at heading zero. This tests the control logic, not physical braking. */
public final class Vt411Test {
    private static int checks;
    private static void check(boolean pass,String message) {
        checks++;
        if(!pass)throw new AssertionError(message);
    }
    private static void near(double expected,double actual,String message) {
        check(Math.abs(expected-actual)<.0001,message+" expected "+expected+" got "+actual);
    }
    private static Pilot pilot(double boundary,double slope,Path output) {
        return new Pilot("diagonal",15,35,output,31,boundary/Math.cos(Math.toRadians(35)),slope);
    }
    private static void verifySpeed(Pilot p,double slope) {
        double remaining=YawAimingMath.distance(p.inputs().lat,p.inputs().lon,p.m.waypointLat(),p.m.waypointLon());
        near(slope,p.m.arrivalSpeedPerMetre(),"active slope");
        near(Math.min(4,remaining*slope),Math.hypot(p.forward,p.right),"submitted speed");
    }
    private static void follow(Pilot p) {
        for(int i=0;i<400 && p.m.approaching();i++) {
            double a=Math.toRadians(p.angle);
            double north=-p.radius*Math.cos(a)+p.forward*.1;
            double east=p.radius*Math.sin(a)+p.right*.1;
            double radius=Math.hypot(north,east);
            if(p.m.route.escapeFirst && p.m.routeIndex==0)
                check(radius>=p.radius-1e-6,"escape does not move inward");
            p.radius=radius;
            p.angle=Math.toDegrees(Math.atan2(east,-north));
            p.advance(100);
            check(p.radius>=31-1e-6 && p.radius*Math.cos(Math.toRadians(p.angle))<=50.001,"travel limits");
        }
        check(p.m.phase==ComeToMeController.Phase.HOLDING && !p.m.tapRoute,"completed without stalling");
        near(.2,p.m.arrivalSpeedPerMetre(),"restore ordinary slope after arrival");
    }
    private static void radii() {
        for(double start:new double[]{31.001,32,32.99,33,34,36,41,47}) {
            Pilot p=pilot(50,.3,null);
            p.radius=start;
            p.single(1);
            p.advance(2000);
            p.target(50);
            double radius=start<33||start>41?36:start;
            near(radius,p.last().radius,"chosen radius at "+start);
            check(p.m.tapRoute && p.m.route.escapeFirst==(start<33),"escape only in gap at "+start);
            p.advance(100);
            verifySpeed(p,.3);
            follow(p);
            double error=Math.toRadians(p.angle-50);
            check(Math.hypot(p.radius*Math.cos(error)-radius,p.radius*Math.sin(error))<=1.001,"arrived at goal");
        }
    }
    private static void blocked(Path output)throws Exception {
        Pilot p=pilot(30,.3,Files.createDirectories(output.resolve("vt411")));
        p.radius=32;
        p.single(1);p.advance(2100);p.target(50);
        AngleRoutePlanner.Plan route=p.m.route;
        long id=p.m.journeyId;
        int outcomes=p.outcomes.size();
        p.twice(2);
        p.target(50);
        check("blocked".equals(p.last().status) && "destination_central_boundary".equals(p.last().reason),"boundary failure");
        check("retained".equals(p.last().routeDecision) && !p.last().cancelledRoute,"retained route reported");
        near(20,p.last().requested,"blocked request");
        check(p.m.route==route && id==p.m.journeyId && outcomes==p.outcomes.size(),"no cancellation on rejection");
        verifySpeed(p,.3);
        MovementCycleLog.record(p.log,p.core,p.time,p.core.cycleId,p.forward,p.right);
        p.log.disable("test");
        long deadline=System.currentTimeMillis()+5000;
        while(p.log.busy() && System.currentTimeMillis()<deadline)Thread.sleep(5);
        check(!p.log.busy(),"log flushed");
        p.advance(2500);p.target(50);
        check(!p.m.taps.pending() && p.decisions.size()==3 && p.m.route==route,"no queued retry");
        follow(p);

        p=pilot(32.5,.3,null);
        p.radius=32;p.twice(1);p.target(35);
        check("blocked".equals(p.last().status) && !p.m.approaching(),"hold survives rejection");
        p.radius=34;p.advance(2500);p.target(35);
        check(p.decisions.size()==1 && !p.m.approaching(),"newly legal route cannot revive tap");
        p.twice(2);p.target(20);
        check(p.m.approaching(),"fresh tap works");
    }
    private static void overlapping() {
        Pilot p=pilot(50,.25,null);
        p.single(1);p.advance(2100);p.target(50);
        verifySpeed(p,.25);
        long id=p.m.journeyId;
        p.angle=38;p.single(2);p.angle=42;p.advance(1999);p.target(50);
        check(p.m.journeyId==id && p.m.taps.pending(),"recognition keeps previous route");
        verifySpeed(p,.25);
        p.advance(1);p.target(53);
        check(p.last().cancelledRoute && p.m.journeyId!=id,"replace only on acceptance");
        p.advance(100);
        check(p.m.attemptElapsedMs>=2100,"overlapping tap preserves original movement clock");
        p.single(3);p.angle=45;p.advance(500);p.single(4);p.target(27);
        near(42,p.last().actual,"pair uses first snapshot");
        p.advance(100);verifySpeed(p,.25);
        p.radius=30.7;p.advance(100);p.twice(5);p.target(27);
        check("ignored".equals(p.last().status) && !p.m.approaching(),"retreat takes priority");

        p=pilot(50,.3,null);
        p.angle=22;p.advance(200);verifySpeed(p,.2);
        p.single(1);p.angle=33;p.advance(2000);p.target(37);
        check("hold".equals(p.last().routeDecision) && !p.m.approaching(),"already within alignment tolerance");
    }
    private static void settingsAndTiming() {
        Pilot p=pilot(50,.3,null);
        p.radius=32;p.angle=20;p.advance(200);
        check(!p.m.approaching() && "destination_inside_planning_clearance".equals(p.m.reason),
                "ordinary alignment does not get a tap escape");
        p.single(1);p.radius=35;p.advance(2000);p.target(35);
        near(35,p.last().radius,"resolve with live distance after leaving gap");
        p=pilot(50,.3,null);
        p.single(1);p.radius=32;p.advance(2000);p.target(50);
        check(p.m.route.escapeFirst,"recheck for gap entered during recognition");
        p=new Pilot("diagonal",10,35,null,23,60,.3);
        p.radius=24;p.twice(1);p.target(25);
        check(p.m.route.escapeFirst,"gap follows configured minimum");
        near(36,p.last().radius,"configured filming distance");
        p=new Pilot("diagonal",15,35,null,0,60,.3);
        p.radius=32;p.twice(1);p.target(20);
        near(32,p.last().radius,"no gap without retreat clearance");
        p=pilot(50,.4,null);
        p.radius=60;p.twice(1);p.advance(100);verifySpeed(p,.4);
        near(4,Math.hypot(p.forward,p.right),"preserve movement cap");
    }
    public static void main(String[] args)throws Exception {
        radii();blocked(Path.of(args[0]));overlapping();settingsAndTiming();
        System.out.println("PASS: "+checks+" VT 4.0.11 tap, command, escape and arrival checks");
    }
}
