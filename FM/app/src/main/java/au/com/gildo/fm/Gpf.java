package au.com.gildo.fm;

import java.util.function.IntSupplier;

/** GPS and fixed signed lead for one LTF session. */
final class Gpf {
    record Fix(long packet, long received, GoTo.Point raw, boolean inRange, boolean riding) {}
    enum RidePan {
        HS_SAME("HS same"), HS_OPPOSITE("HS opposite"), GOTOF("GOTOF"), HOLD("Hold pan");
        final String label;
        RidePan(String label) { this.label=label; }
        boolean hs() { return this==HS_SAME || this==HS_OPPOSITE; }
    }

    record AimOptions(int side, boolean useLead, double leadM, long revision, boolean leadAfterTakeoff,
                      RidePan ridePan, boolean oppositeGoto) {
        AimOptions(int side,boolean useLead,double leadM,long revision,boolean after) {
            this(side,useLead,leadM,revision,after,RidePan.HS_SAME,false);
        }
        int rideSide() {
            return ridePan==RidePan.HS_OPPOSITE || (ridePan==RidePan.GOTOF && oppositeGoto) ? -side : side;
        }
        String branch() {
            int first=switch(ridePan) {
                case HS_SAME -> 1;
                case HS_OPPOSITE -> 3;
                case GOTOF -> oppositeGoto?9:5;
                case HOLD -> 7;
            };
            int id=first+(side<0?1:0);
            return id==10?"S05-10":"S05-0"+id;
        }
        AimOptions(int side,boolean useLead,double leadM,long revision) { this(side,useLead,leadM,revision,useLead); }
        AimOptions forMove(boolean wave) {
            if (!wave) return this;
            boolean lead=leadAfterTakeoff && ridePan!=RidePan.HOLD;
            return side==rideSide() && useLead==lead ? this :
                new AimOptions(rideSide(),lead,leadM,revision,leadAfterTakeoff,ridePan,oppositeGoto);
        }
        double appliedM() { return useLead ? leadM : 0; }
        boolean sameAim(AimOptions other) { return other!=null && side==other.side && appliedM()==other.appliedM(); }
    }

    private final GoTo.Point pivot;
    double targetElevation() { return elevation; }
    void setTargetElevation(double metres) { elevation=metres; }
    private double elevation;
    private final double maxAge, minimumRange, jumpKmh, rideKmh;
    private final GoTo.Trace log;
    private final IntSupplier selectedSide;
    private LoRaTelemetry accepted, rejected;
    // Owned by this LTF session. Input resets clear freshness, but keep the chosen test position.
    private LoRaTelemetry frozenPosition;
    interface PhotoFix { void accepted(Fix fix,double groundKmh); }
    private PhotoFix photos;
    void observePhotos(PhotoFix observer) { photos=observer; }
    private volatile Fix latest;
    private long lastSender = -1, lastRide = -1, lastOppositeRide = -1, rejectedSince;
    private int rejectedRepeats, moveSide;
    private long lastMoveRide = -1;
    private long windowDurationMs = 60_000, windowId;
    private volatile long generation;
    long generation() { return generation; }
    void configureWindow(long durationMs) { windowDurationMs = durationMs; }
    private String windowSource;
    private LtfStages stages;
    private LtfSimulation simulation;
    void simulation(LtfSimulation sim) { simulation=sim; }
    boolean simulating() { return simulation!=null && simulation.active(); }
    // Keep fresh() strictly real for RX, Heltec taps and takeoff decisions.
    Fix trackingFix(long now) {
        if(!simulating()) return fresh(now);
        return now<simulation.until()?simulation.target():null;
    }
    boolean startSimulation(long now) {
        if(simulating()) return false;
        var real=fresh(now);
        if(real!=null && accepted!=null && frozenPosition!=null) {
            // "Freeze GPS coordinates" affects ordinary tracking only. Home is the actual radio fix.
            real=new Fix(real.packet(),real.received(),new GoTo.Point(accepted.lat,accepted.lon,elevation),real.inRange(),false);
        }
        if(!simulation.start(real,now)) return false;
        clearArm();
        lastRide=lastMoveRide=lastOppositeRide=-1;
        windowSource=null;
        stages.simulation(now,true,"calibration",latest.packet());
        return true;
    }
    void exitSimulation(long now,String reason) {
        if(!simulating()) return;
        simulation.exit(now,reason);
        stages.simulation(now,false,reason,latest==null?null:latest.packet());
    }
    void liveStages(LtfStages stages) { this.stages=stages; }
    Gpf.AimOptions moveAim(AimOptions requested,boolean ride) {
        return stages==null?requested.forMove(ride):stages.aim(requested,ride);
    }
    String trackingStage() { return stages==null?"S01":stages.stage(); }
    boolean zeroLeadAtTap() { return stages!=null && stages.zeroLeadAtTap(); }

    // Advance on each record (also in multi-record UDP batches) and during silence.
    void advance(long now) {
        if(simulating() && now>=simulation.until()) exitSimulation(now,"timer expired");
        if(stages==null) return;
        tapArmed(now);
        if(lastRide>=0 && now>=rideUntil()) finishRide(rideUntil(),"ride deadline",null);
        stages.advance(now,maxAge);
    }

    private void finishRide(long at,String reason,Long packet) {
        long deadline=rideUntil();
        lastRide=lastMoveRide=-1;
        stages.endRide(at,reason,packet,deadline);
    }
    private long armDurationMs=5000, armUntil=-1, tapReceived=-1, armSerial, videoWindowId;
    private double tapDistanceM=1.0, tapWaveKmh;
    private String tapType;
    private volatile int receivedTaps,tapTakeoffs,speedTakeoffs;
    int tapTakeoffs() { return tapTakeoffs; }
    int speedTakeoffs() { return speedTakeoffs; }
    private java.util.function.Supplier<AimOptions> rideOptions;
    void useRideOptions(java.util.function.Supplier<AimOptions> supplier) { rideOptions=supplier; }
    private java.util.EnumMap<LtfRulePair,LtfRulePair.Settings> rules;
    void configureRules(java.util.EnumMap<LtfRulePair,LtfRulePair.Settings> settings) {
        rules=new java.util.EnumMap<>(settings);
    }
    private AimOptions selection() {
        return rideOptions!=null?rideOptions.get():new AimOptions(selectedSide.getAsInt(),false,0,0);
    }
    LtfRulePair.Settings rulesFor(AimOptions selected) {
        return rules==null?LtfRulePair.Settings.LEGACY:rules.get(LtfRulePair.of(selected));
    }
    String ruleSummary(AimOptions selected) {
        var pair=LtfRulePair.of(selected);
        var config=rulesFor(selected);
        return pair.group+"-"+selected.branch()+" "+pair+" "+config.rule()+
            (config.closerOnly()?" R2 ":" R1 ")+config.referenceName(selected)+
            (config.anyDirection()?" / speed any":" / speed directional");
    }
    int receivedTaps() { return receivedTaps; }
    private int armSide;
    private LtfRulePair armPair;
    private Fix tapOrigin;
    private LtfTapRules armedPath;
    private double heldAim=Double.NaN;
    private java.util.ArrayDeque<Fix> awaitingAim;

    boolean needsTapHeading() {
        return armUntil>=0 && !Double.isFinite(heldAim) && rulesFor(selection()).rule().needsAim();
    }
    // The other live rules can log the stopped heading without waiting for it to test a fix.
    boolean wantsTapAimLog() {
        return rules!=null && armUntil>=0 && !Double.isFinite(heldAim) && !needsTapHeading();
    }
    void tapAimUnavailable(String reason) {
        log.event("ltf_tap_aim_unavailable","tapReceivedMs",tapReceived,"reason",reason);
    }
    void holdTapHeading(GoTo.PanSample sample,double heading,long now) {
        if(!tapArmed(now) || Double.isFinite(heldAim) || sample.timeMs()<tapReceived) return;
        heldAim=heading;
        log.event("ltf_tap_aim","tapReceivedMs",tapReceived,"headingDeg",heading,
            "encoderCount",sample.count(),"encoderReadMs",sample.timeMs());
        // A tap and multiple fixes can arrive in one batch before Stop is acknowledged.
        // Only replay the tap checks. Speed, shutter and telemetry already saw these fixes.
        var path=awaitingAim;
        awaitingAim=null;
        var mode=selection();
        if(path==null || armPair!=LtfRulePair.of(mode) || armSide!=mode.side()) return;
        Fix previous=path.removeFirst();
        for(Fix fix:path) {
            if(now-fix.received()>maxAge) {
                seedPath(mode,fix);
            } else if(armUntil>=0) {
                var origin=evaluateArmedFix(fix,previous,mode);
                if(origin!=null && panFix!=null) panFix.accepted(fix,origin);
            } else if(panFix!=null) panFix.accepted(fix,null);
            previous=fix;
        }
    }
    private void seedPath(AimOptions mode,Fix start) {
        awaitingAim=null;
        armSide=mode.side();
        armPair=LtfRulePair.of(mode);
        var config=rulesFor(mode);
        armedPath=start==null?null:new LtfTapRules(pivot,config,config.testSide(mode),start);
    }
    // Feed every accepted fix, including multiple fixes read in one UDP batch.
    // Only the fix that opens a tap-distance ride carries the original tap position.
    interface PanFix { void accepted(Fix fix, Fix openingTap); }
    private PanFix panFix;
    void observePan(PanFix observer) { panFix=observer; }

    void configureTap(long durationMs,double distanceM,double speedKmh) {
        armDurationMs=durationMs;
        tapDistanceM=distanceM;
        tapWaveKmh=speedKmh;
    }

    long armSerial() { return armSerial; }

    boolean tapArmed(long now) {
        if(armUntil>=0 && now>=armUntil) {
            if(stages!=null) stages.armExpired(armUntil);
            log.event("ltf_tap_expired","tapReceivedMs",tapReceived,"untilMs",armUntil,"checkedMs",now);
            clearArm();
        }
        return armUntil>=0;
    }

    // An armed tap and the ride it opens share one recording owner.
    long videoWindowId() { return videoWindowId; }
    long videoUntil(long now) { return tapArmed(now)?armUntil:rideUntil(); }

    private void clearArm() {
        armUntil=-1;
        tapOrigin=null;
        armedPath=null;
        awaitingAim=null;
        heldAim=Double.NaN;
    }
    String windowSource() { return windowSource; }
    long windowId() { return windowId; }

    Gpf(GoTo.Point pivot, double elevation, double maxAge, double minimumRange, double jumpKmh,
        double rideKmh, IntSupplier selectedSide, GoTo.Trace log) {
        this.pivot = pivot;
        this.elevation = elevation;
        this.maxAge = maxAge;
        this.minimumRange = Math.max(.1, minimumRange);
        this.jumpKmh = jumpKmh;
        this.rideKmh = rideKmh;
        this.tapWaveKmh = rideKmh;
        this.log = log;
        this.selectedSide = selectedSide;
    }

    void reset() { reset(GoTo.now()); }
    private void reset(long at) {
        if(simulation!=null) simulation.cancelPending();
        exitSimulation(at,"GPS source reset");
        if(stages!=null) stages.reset(at);
        generation++;
        clearArm();
        accepted = rejected = null;
        latest = null;
        lastSender = lastRide = lastMoveRide = lastOppositeRide = -1;
    }

    long rideUntil() { return lastRide < 0 ? -1 : lastRide + windowDurationMs; }

    void tapTakeoff(long received,String type) { tapTakeoff(received,type,null); }

    void tapTakeoff(long received,String type,LoRaEvents.Key key) {
        advance(received);
        if(simulation!=null) simulation.cancelPending();
        exitSimulation(received,"Heltec tap");
        receivedTaps++;
        Fix fix=fresh(received);
        if(inWaveWindow(received,windowDurationMs)) {
            log.event("ltf_takeoff","source",type,"opened",false,"waveWindowId",windowId,
                "receivedMs",received,"untilMs",rideUntil(),"packet",fix==null?null:fix.packet());
            return;
        }
        if(!tapArmed(received)) videoWindowId++;
        armSerial++;
        tapReceived=received;
        armUntil=received+armDurationMs;
        tapType=type;
        var mode=selection();
        heldAim=Double.NaN;
        tapOrigin=fix!=null && fix.inRange()?fix:null;
        seedPath(mode,tapOrigin);
        if(stages!=null) stages.arm(received,type,key,tapOrigin==null?null:tapOrigin.packet());
        log.event("ltf_tap_armed","source",type,"receivedMs",received,"untilMs",armUntil,
            "takeoffSettings",ruleSummary(mode),"selectedSide",armSide,"thresholdM",tapDistanceM,"thresholdKmh",tapWaveKmh,
            "packet",tapOrigin==null?null:tapOrigin.packet());
    }

    private Fix evaluateArmedFix(Fix fix,Fix previous,AimOptions mode) {
        if(!tapArmed(fix.received())) return null;
        if(!fix.inRange()) { armedPath=null; awaitingAim=null; return null; }
        if(tapOrigin==null) tapOrigin=fix;
        int side=mode.side();
        if(armedPath==null || side!=armSide || armPair!=LtfRulePair.of(mode) || previous==null
                || !previous.inRange() || fix.received()-previous.received()>maxAge) {
            seedPath(mode,fix);
            log.event("ltf_tap_reference","packet",fix.packet(),"takeoffSettings",ruleSummary(mode));
            return null;
        }
        var config=armedPath.settings;
        if(config.rule().needsAim() && !Double.isFinite(heldAim)) {
            if(awaitingAim==null) {
                awaitingAim=new java.util.ArrayDeque<>();
                awaitingAim.add(previous);
            }
            awaitingAim.add(fix);
            while(awaitingAim.size()>2 && fix.received()-awaitingAim.getFirst().received()>maxAge) {
                awaitingAim.removeFirst();
                armedPath=new LtfTapRules(pivot,config,config.testSide(mode),awaitingAim.getFirst());
            }
            log.event("ltf_tap_wait_aim","packet",fix.packet(),"tapRule",config.rule().name());
            return null;
        }
        var step=armedPath.evaluate(fix,previous,heldAim,tapDistanceM);
        Fix ref=step.reference();
        double distance=step.progress();
        String decision=switch(step.action()) {
            case WAIT -> "wait";
            case UPDATE_REFERENCE -> config.rule()==LtfTapRules.Rule.S?"furthest from pivot":"advance reference";
            case TAKEOFF -> "takeoff";
        };
        log.event("ltf_tap_distance","packet",fix.packet(),"referencePacket",ref.packet(),
            "referenceReceivedMs",ref.received(),"tapPacket",tapOrigin.packet(),
            "tapReceivedMs",tapReceived,"receivedMs",fix.received(),"selectedSide",side,"sidewaysM",distance,
            "takeoffSettings",ruleSummary(mode),"tapRule",config.rule().name(),"testSide",armedPath.side,
            "referenceType",config.referenceName(mode),"rangeRule",config.closerOnly()?"R2":"R1",
            "heldAimDeg",config.rule().needsAim()?heldAim:null,"crossedAim",step.crossed(),
            "rangeM",step.range(),"previousRangeM",step.previousRange(),"referenceRangeM",step.referenceRange(),
            "inward",step.inward(),"thresholdM",tapDistanceM,"decision",decision);
        if(step.action()!=LtfTapRules.Action.TAKEOFF) return null;
        windowId++;
        tapTakeoffs++;
        windowSource=tapType;
        lastRide=fix.received();
        if(moveSide==side) lastMoveRide=lastRide;
        if(stages!=null) stages.takeoff(lastRide,windowId,tapType,fix.packet());
        log.event("ltf_takeoff","source",tapType,"opened",true,"waveWindowId",windowId,
            "tapReceivedMs",tapReceived,"receivedMs",lastRide,"untilMs",rideUntil(),"packet",fix.packet(),
            "referencePacket",ref.packet(),"referenceReceivedMs",ref.received(),
            "takeoffSettings",ruleSummary(mode),"testSide",armedPath.side,
            "sidewaysM",distance,"thresholdM",tapDistanceM,"tapPacket",tapOrigin.packet());
        Fix originAtTap=tapOrigin;
        clearArm();
        return originAtTap;
    }

    void observe(LoRaTelemetry fix, long received, String rejection) {
        observe(fix, received, rejection, false);
    }

    void observe(LoRaTelemetry fix, long received, String rejection, boolean freezeCoordinates) {
        observe(fix, received, rejection, freezeCoordinates, fix == null ? null : fix.deviceId);
    }

    void observe(LoRaTelemetry fix, long received, String rejection, boolean freezeCoordinates, Long deviceId) {
        observe(fix,received,rejection,freezeCoordinates,deviceId,received,null);
    }

    // Loko status replies share the UDP socket. Only GPS records can break a slow run.
    void observeLive(String line,LoRaTelemetry fix,long received,String rejection,boolean freezeCoordinates,Long deviceId,long checkedAt) {
        if(fix==null && line!=null) {
            String record=line.trim();
            if(record.equals("RAW,NOFIX") || record.startsWith("RAW,NOFIX,")) rejection="NOFIX";
            else if(!record.equals("RX,GPS") && !record.startsWith("RX,GPS,")) {
                advance(received);
                log.event("ltf_receiver_status","receivedMs",received,"reason","non-position record");
                return;
            }
        }
        observe(fix,received,rejection,freezeCoordinates,deviceId,checkedAt,line);
    }

    private void observe(LoRaTelemetry fix,long received,String rejection,boolean freezeCoordinates,Long deviceId,long checkedAt,String receiverLine) {
        advance(received);
        var rx=LtfReception.read(receiverLine,fix);
        log.event("gpf_raw", "packet", rx.packet(),
            "latitude", fix == null ? null : fix.lat, "longitude", fix == null ? null : fix.lon,
            "receivedMs", received, "senderMs", rx.senderMs(), "rejection", rejection,
            "freezeGpsCoordinates", freezeCoordinates, "deviceId", deviceId,
            "rssi", rx.rssi(), "snr", rx.snr(), "satellites", rx.satellites(), "hdop", rx.hdop(), "missed", rx.missed());
        if (fix==null || rejection!=null || !Double.isFinite(fix.lat) || !Double.isFinite(fix.lon)
                || Math.abs(fix.lat)>90 || Math.abs(fix.lon)>180) {
            if(stages!=null) stages.breakSlow(received,rejection==null?"no valid GPS fix":rejection);
            return;
        }
        if (lastSender >= 0 && ((fix.senderMs - lastSender) & 0xffffffffL) >= 0x80000000L) reset(received);
        lastSender = fix.senderMs;
        boolean usableSpeed=true;
        double kmh = 0;
        LoRaTelemetry previous = accepted;
        if (accepted != null) {
            long interval = (fix.senderMs - accepted.senderMs) & 0xffffffffL;
            double distance = Geo.distance(accepted.lat, accepted.lon, fix.lat, fix.lon);
            kmh = interval > 0 ? distance * 3600 / interval : Double.POSITIVE_INFINITY;
            boolean repeat = rejected != null && rejected.lat == fix.lat && rejected.lon == fix.lon;
            if (!repeat) {
                rejectedSince = received;
                rejectedRepeats = 0;
            }
            if (repeat) rejectedRepeats++;
            boolean reacquired = repeat && rejectedRepeats >= 2 && received - rejectedSince >= maxAge && kmh <= jumpKmh;
            if (!reacquired && (kmh > jumpKmh || repeat)) {
                if(stages!=null) stages.breakSlow(received,"rejected GPS jump");
                rejected = fix;
                log.event("gpf_rejected_jump", "packet", fix.sequence, "anchorPacket", accepted.sequence,
                    "distanceM", distance, "intervalMs", interval);
                return;
            }
            if (reacquired) {
                usableSpeed=false;
                kmh = 0;
                log.event("gpf_reacquired", "packet", fix.sequence);
            }
        }
        accepted = fix;
        rejected = null;
        boolean inRange = !insideMinimum();
        LoRaTelemetry position = fix;
        if (freezeCoordinates) {
            if (frozenPosition == null && inRange) {
                frozenPosition = fix;
                log.event("ltf_gps_position_frozen", "packet", fix.sequence, "receivedMs", received,
                    "latitude", fix.lat, "longitude", fix.lon);
            }
            if (frozenPosition != null) position = frozenPosition;
            kmh = 0;
        }
        var point = new GoTo.Point(position.lat, position.lon, elevation);
        if(simulating()) {
            latest=new Fix(fix.sequence,received,point,inRange,false);
            log.event("gpf_accepted","packet",fix.sequence,"groundKmh",kmh,"waveRide",false,
                "insideMinimum",!inRange,"simulationBackground",true);
            return;
        }
        var selected=selection();
        boolean opening=!inWaveWindow(received,windowDurationMs);
        boolean any=rulesFor(selected).anyDirection();
        // Only an armed opening uses the tap threshold. Zoom, the speed flag and
        // slowdown qualification always use the normal wave speed.
        boolean armed=opening && tapArmed(received);
        double threshold=armed?tapWaveKmh:rideKmh;
        boolean riding=kmh>rideKmh;
        var check=LtfSpeedRules.evaluate(pivot,previous,fix,minimumRange,inRange,kmh,threshold,selected,opening,any);
        if ((check.aboveThreshold() || riding) && inRange && previous != null) {
            int direction=check.direction(), side=check.selectedSide();
            boolean qualifies=check.action()!=LtfSpeedRules.Action.IGNORE;
            boolean zoom=riding && direction==-side;
            if(stages!=null && opening && check.aboveThreshold()) log.event("ltf_speed_check","stepId","S03","packet",fix.sequence,
                "direction",direction,"selectedSide",side,"groundKmh",kmh,"thresholdKmh",threshold,"tapArmed",armed,
                "anyDirection",any,"qualifies",qualifies,
                "takeoffSettings",ruleSummary(selected),
                "ruleId",qualifies?"SPEED-GO":!check.priorInRange()?"SPEED-RANGE":direction==0?"SPEED-RADIAL":"TRACK-04");
            // The next move and the in-flight move can have different selections.
            boolean extendsMove=moveSide!=0 && ((riding && direction==moveSide) ||
                (qualifies && selected.ridePan()==RidePan.HS_SAME && moveSide==side));
            if (extendsMove) lastMoveRide=received;
            // Keep opposite zoom independent of the start/renewal direction setting.
            if (zoom) lastOppositeRide = received;
            if (qualifies) {
                Long armedTap=armed?tapReceived:null;
                if (check.action()==LtfSpeedRules.Action.OPEN_RIDE) {
                    if(armedTap==null) videoWindowId++;
                    windowId++;
                    speedTakeoffs++;
                    windowSource="speed";
                }
                clearArm();
                lastRide = received;
                if(opening && stages!=null) stages.takeoff(received,windowId,windowSource,fix.sequence);
                log.event("ltf_takeoff","source","speed","opened",opening,"waveWindowId",windowId,"armedTapReceivedMs",armedTap,
                    "receivedMs",received,"untilMs",rideUntil(),"packet",fix.sequence,"groundKmh",kmh,
                    "thresholdKmh",threshold,"tapArmed",armed,"selectedSide",side,"direction",direction,"anyDirection",any,
                    "takeoffSettings",ruleSummary(selected));
            }
            log.event("gpf_fast_direction", "packet", fix.sequence, "direction",
                direction > 0 ? "CW" : direction < 0 ? "ACW" : !check.priorInRange()?"unknown":"radial",
                "selectedSide", side > 0 ? "CW" : "ACW", "groundKmh", kmh, "thresholdKmh",threshold,"tapArmed",armed,
                "anyDirection",any,"rideDecision",qualifies?(opening?"open":"renew"):"ignore",
                "timer",qualifies?"pan":zoom?"zoom":"none","zoomRenewed",zoom,
                "receivedMs", received, "activeMoveSide", moveSide, "extendsActivePan", extendsMove);
        }
        if(stages!=null && !stages.inRide() && !check.aboveThreshold() && inRange)
            log.event("ltf_speed_check","stepId","S03","packet",fix.sequence,"ruleId","SPEED-LOW",
                "groundKmh",kmh,"thresholdKmh",threshold,"tapArmed",armed,"qualifies",false);
        Fix next = new Fix(fix.sequence, received, point, inRange, riding);
        Fix openingTap=evaluateArmedFix(next,latest,selected);
        latest=next;
        if(stages!=null) {
            // A qualifying speed fix wins over crossing the S00 distance on this same input.
            if(checkedAt-received>maxAge || checkedAt<received) stages.breakSlow(received,"stale fix");
            else {
                stages.position(next);
                if(!inRange) stages.breakSlow(received,"inside minimum range");
                else if(!usableSpeed) stages.breakSlow(received,"GPS reacquired");
                else if(stages.endsEarly(fix,received,kmh,rideKmh,maxAge))
                    finishRide(received,"confirmed slowdown",fix.sequence);
            }
        }
        log.event("gpf_accepted", "packet", fix.sequence, "groundKmh", kmh,
            "waveRide", riding, "insideMinimum", !latest.inRange(),
            "frozenFromPacket", freezeCoordinates && frozenPosition != null ? frozenPosition.sequence : null);
        if(photos!=null) photos.accepted(latest,kmh);
        if(panFix!=null) panFix.accepted(next,openingTap);
    }

    double signedLead(AimOptions options) {
        return options.side() * options.appliedM();
    }

    GoTo.Point aim(Fix fix, AimOptions options) {
        return options.appliedM()!=0 ? LiveGpsSource.rotateAroundMount(pivot, fix.raw(), signedLead(options)) : fix.raw();
    }

    boolean insideMinimum() {
        return accepted != null && Geo.distance(pivot.lat(), pivot.lon(), accepted.lat, accepted.lon) < minimumRange;
    }

    Fix fresh(long now) {
        Fix fix=latest;
        return fix != null && now >= fix.received && now - fix.received <= maxAge ? fix : null;
    }

    long oppositeZoomUntil(long durationMs) {
        return lastOppositeRide < 0 ? -1 : lastOppositeRide + durationMs;
    }

    void beginMove(int side) {
        moveSide = side;
        lastMoveRide = lastRide; // Keep the remaining time of an already open ride window.
    }

    void finishMove() { moveSide = 0; lastMoveRide = -1; }

    boolean effectivePanWindow(long now, long durationMs) {
        // A latched motor direction cannot open a ride during intro, arming or post-ride.
        if(stages!=null && !stages.inRide()) return false;
        if (moveSide == 0 || (rideOptions!=null && rideOptions.get().ridePan()!=RidePan.HS_SAME))
            return inWaveWindow(now, durationMs);
        return lastMoveRide >= 0 && now - lastMoveRide < durationMs;
    }

    boolean inWaveWindow(long now, long durationMs) {
        return lastRide >= 0 && now - lastRide < durationMs;
    }
}
