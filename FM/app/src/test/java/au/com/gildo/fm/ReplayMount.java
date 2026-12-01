package au.com.gildo.fm;

import java.io.IOException;
import java.util.function.LongSupplier;

/** Ideal motors for session replay: move at the programmed rate between commands. */
final class ReplayMount implements GoTo.Model {
    static final int CPR=1<<20, FREQUENCY=1_000_000;
    static final GoTo.PanTiming PAN=new GoTo.PanTiming(FREQUENCY,16);
    private final LongSupplier clock;
    private final Axis[] axes={new Axis(),new Axis()};
    private static final class Axis {
        double position,remaining,rate;
        int direction=1,period=1,target;
        long time;
        boolean moving,hs;
        void update(long now) {
            if(moving) {
                double distance=rate*Math.max(0,now-time)/1000;
                if(!hs && distance>=remaining){distance=remaining; moving=false;}
                position+=direction*distance;
                remaining-=distance;
            }
            time=now;
        }
        int count(){return (int)Math.round(position)&0xffffff;}
    }
    ReplayMount(LongSupplier clock,int pan,int tilt){
        this.clock=clock;axes[0].position=pan;axes[1].position=tilt;
    }
    public long time(){return clock.getAsLong();}
    public String reply(String command,long now) throws IOException {
        Axis a=axes[command.charAt(1)-'1'];
        a.update(now);
        switch(command.charAt(0)) {
            case 'f': return a.moving?"011":"001";
            case 'j': return GoTo.encode(a.count());
            case 'G': a.hs=command.charAt(2)=='3'; a.direction=command.charAt(3)=='0'?1:-1;break;
            case 'I': a.period=GoTo.decode(command.substring(2));break;
            case 'S': a.target=GoTo.decode(command.substring(2));break;
            case 'J':
                a.rate=FREQUENCY*(a.hs?(double)PAN.ratio():1.0)/a.period;
                // Absolute pan positioning runs at the replay PR model's assumed 3 degrees/s.
                if (!a.hs && command.charAt(1)=='1') a.rate=CPR*3.0/360;
                a.remaining=Math.abs(GoTo.delta(a.target,a.count()));a.moving=a.hs||a.remaining>0;
                break;
            case 'K': a.moving=false;break;
            default: throw new IOException("Unsupported simulated command "+command);
        }
        return "";
    }
}
