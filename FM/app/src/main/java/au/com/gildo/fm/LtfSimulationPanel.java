package au.com.gildo.fm;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.text.*;
import android.view.View;
import android.widget.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import static au.com.gildo.fm.LtfSimulation.Action;

/** Live LTF controls. UI actions post intents only. The LTF worker owns GTi commands. */
final class LtfSimulationPanel extends LinearLayout {
    private LtfSimulation sim;
    private FmService service;
    private final LinearLayout body;
    private final Button toggle,move,home,up,down,apply,cancel,test;
    private final TextView message,metrics,trimStatus,rate;
    private final TextView[] savedElevations=new TextView[3], calculatedElevations=new TextView[3];
    private final EditText distance,multiplier;
    private final PathView path;
    private long session=-1;
    private boolean binding;
    private final Runnable update=new Runnable() {
        public void run() {
            if(sim==null || !isAttachedToWindow()) return;
            refresh();
            postDelayed(this,250);
        }
    };

    LtfSimulationPanel(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);
        toggle=button(this,"Enable simulation",()->{
            if(sim!=null) sim.request(sim.active()?Action.EXIT:Action.ENABLE,0);
        });
        toggle.setBackgroundTintList(ColorStateList.valueOf(0xffffa43c));
        toggle.setTextColor(0xff342008);
        label(this,"Simulation moves the real mount. Lead stays at 0 m.");
        message=label(this,"");
        body=column(this);
        body.setVisibility(GONE);
        title("1   Direction simulation · GOTOF");
        var controls=row();
        var direction=select(column(controls),"Direction","OUT","IN","ACW","CW");
        distance=number(column(controls),"Distance (m)");
        var buttons=row();
        move=button(buttons,"Move to target",()->{
            double d=value(distance);
            if(sim!=null && d>0) sim.request(Action.valueOf(direction.getSelectedItem().toString()),d);
        });
        home=button(buttons,"Return to H",()->{ if(sim!=null) sim.request(Action.HOME,0); });
        metrics=label(body,"");
        path=new PathView(context);
        body.addView(path,new LayoutParams(LayoutParams.MATCH_PARENT,dp(158)));
        title("2   Tilt adjustment");
        var headings=row();
        for(String heading:new String[]{"Elevation (m)","Saved","Calculated"}) {
            var v=label(headings,heading);
            v.setTypeface(Typeface.DEFAULT_BOLD);
            if(headings.getChildCount()>1) v.setGravity(android.view.Gravity.END);
        }
        String[] names={"Pivot","Landmark","Target"};
        for(int i=0;i<names.length;i++) {
            var line=row();
            label(line,names[i]);
            savedElevations[i]=label(line,"—");
            calculatedElevations[i]=label(line,"—");
            savedElevations[i].setGravity(android.view.Gravity.END);
            calculatedElevations[i].setGravity(android.view.Gravity.END);
            if(i==2) calculatedElevations[i].setTypeface(Typeface.DEFAULT_BOLD);
        }
        label(body,"Each estimate holds the other two saved heights fixed. Only Target can be applied.");
        var angle=select(body,"Degrees per press","0.05","0.1","0.2","0.5","1");
        angle.setSelection(1);
        var trim=row();
        up=button(trim,"Tilt ↑ Up",()->{
            if(sim!=null) sim.request(Action.TILT,Double.parseDouble(angle.getSelectedItem().toString()));
        });
        down=button(trim,"Tilt ↓ Down",()->{
            if(sim!=null) sim.request(Action.TILT,-Double.parseDouble(angle.getSelectedItem().toString()));
        });
        trimStatus=label(body,"");
        var decision=row();
        apply=button(decision,"Apply adjustment",()->{ if(sim!=null) sim.request(Action.APPLY_TILT,0); });
        cancel=button(decision,"Cancel",()->{ if(sim!=null) sim.request(Action.CANCEL_TILT,0); });
        label(body,"Apply saves the measured elevation. Cancel returns to the tilt before your first step.");
        title("3   HS simulation");
        label(body,"LTF range-based HS speed multiplier");
        var speed=row();
        button(speed,"− 0.1",()->adjust(-1));
        multiplier=number(speed,null);
        multiplier.setContentDescription("HS speed multiplier");
        button(speed,"+ 0.1",()->adjust(1));
        multiplier.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable s) {
                if(binding || sim==null) return;
                double v=value(multiplier);
                if(v>0) sim.multiplier(v);
                refresh();
            }
        });
        rate=label(body,"");
        var hs=select(body,"HS direction","ACW","CW");
        test=button(body,"Run HS for 2 seconds",()->{
            if(sim!=null && value(multiplier)>0) sim.request(Action.HS,hs.getSelectedItemPosition()==0?-1:1);
        });
        label(body,"Multiplier changes save automatically for live LTF. After HS, the camera holds its heading.");
    }

    void bind(FmService owner) {
        var next=owner==null?null:owner.ltfSimulation();
        service=next==null?null:owner;
        if(next!=sim) {
            sim=next;
            session=-1;
            removeCallbacks(update);
            if(sim!=null) post(update);
        }
        setVisibility(sim==null?GONE:VISIBLE);
        if(sim!=null) refresh();
        else path.show(null);
    }
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(update);
        if(sim!=null) post(update);
    }
    protected void onDetachedFromWindow() {
        removeCallbacks(update);
        super.onDetachedFromWindow();
    }
    private void adjust(int direction) {
        if(sim==null) return;
        var v=BigDecimal.valueOf(sim.speeds().multiplier()).add(BigDecimal.valueOf(direction,1));
        if(v.signum()>0) multiplier.setText(v.stripTrailingZeros().toPlainString());
    }
    private static String fmt(String format,Object... data) { return String.format(Locale.US,format,data); }
    private static String number(double v) { return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString(); }
    private void heights(TextView[] cells,LtfElevations values) {
        double[] heights={values.pivot(),values.landmark(),values.target()};
        for(int i=0;i<heights.length;i++) {
            String m=Double.isFinite(heights[i])?fmt("%.3f",heights[i]):"—";
            if(!TextUtils.equals(cells[i].getText(),m)) cells[i].setText(m);
        }
    }
    private void refresh() {
        var state=sim.state();
        long seconds=Math.max(0,(state.until()-GoTo.now()+999)/1000);
        toggle.setText(state.active()?fmt("Exit simulation  ·  %d:%02d",seconds/60,seconds%60):"Enable simulation");
        body.setVisibility(state.active()?VISIBLE:GONE);
        message.setText(state.message());
        message.setVisibility(state.message().isEmpty()?GONE:VISIBLE);
        path.show(state.active()?state.path():null);
        if(!state.active()) return;
        var speeds=sim.speeds();
        if(session!=state.session()) {
            session=state.session();
            binding=true;
            distance.setText(number(sim.distance()));
            multiplier.setText(number(speeds.multiplier()));
            binding=false;
        }
        heights(savedElevations,state.saved());
        heights(calculatedElevations,state.calculated());
        var p=state.last();
        String offset=p.cw()==0 && p.out()==0?"At H":fmt("%.2f m %s   ·   %.2f m %s",
            Math.abs(p.cw()),p.cw()<0?"ACW":"CW",Math.abs(p.out()),p.out()<0?"IN":"OUT");
        String gap=!Double.isFinite(state.gap())?"Waiting for encoder":fmt("%.2f m %s",Math.abs(state.gap()),
            Math.abs(state.gap())<.005?"":state.gap()>0?"CW":"ACW");
        metrics.setText(fmt("H (Home) to mount     %.2f m\nOffset from H     %s\nTarget to mount distance     %.2f m\nTarget from camera aim     %s\nPan     %s",
            state.home(),offset,p.range(),gap,state.pan()));
        boolean settled=state.pan().equals("Stopped") || state.pan().equals("Holding heading");
        boolean moving=state.pan().equals("HS test") || state.pan().equals("Stopping");
        boolean pending=service.ltfPendingTilt();
        boolean tiltReady=service.ltfCanNudgeTilt();
        boolean busy=service.ltfHasTilt() && !tiltReady;
        move.setEnabled(!moving && !pending && !busy);
        home.setEnabled(!moving && !pending && !busy);
        up.setEnabled(settled && tiltReady);
        down.setEnabled(settled && tiltReady);
        apply.setEnabled(settled && tiltReady && pending);
        cancel.setEnabled(settled && tiltReady && pending);
        trimStatus.setText(service.ltfHasTilt()?service.ltfTiltMessage():"Tilt motor disabled");
        double sidereal=speeds.rate(true,p.range());
        rate.setText(fmt("%.2f m from mount   ·   %.0f× sidereal\n2 s at this speed   ·   %.2f°",
            p.range(),sidereal,sidereal*720/GoTo.SIDEREAL_DAY_SECONDS));
        test.setEnabled(settled && !busy && multiplier.getError()==null);
    }
    private double value(EditText field) {
        try {
            double n=Double.parseDouble(field.getText().toString().replace(',','.'));
            if(n>0 && Double.isFinite(n)) { field.setError(null); return n; }
        } catch(NumberFormatException ignored) {}
        field.setError("Enter a positive number");
        return 0;
    }
    private int dp(int d) { return Math.round(getResources().getDisplayMetrics().density*d); }
    private void add(LinearLayout parent,View view) {
        boolean pair=parent.getOrientation()==HORIZONTAL;
        parent.addView(view,new LayoutParams(pair?0:LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,pair?1:0));
    }
    private LinearLayout column(LinearLayout parent) {
        var c=new LinearLayout(getContext()); c.setOrientation(VERTICAL); add(parent,c); return c;
    }
    private LinearLayout row() {
        var r=new LinearLayout(getContext()); add(body,r); return r;
    }
    private TextView label(LinearLayout parent,String text) {
        var v=new TextView(getContext()); v.setTextSize(14); v.setText(text); v.setPadding(dp(5),dp(4),dp(5),dp(4));
        add(parent,v); return v;
    }
    private void title(String text) {
        var v=label(body,text);
        v.setTextColor(0xff123f3e); v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(16); v.setBackgroundColor(0xffd9eeea);
    }
    private Button button(LinearLayout parent,String text,Runnable press) {
        var b=new Button(getContext()); b.setText(text); b.setAllCaps(false); b.setOnClickListener(v->press.run());
        add(parent,b); return b;
    }
    private Spinner select(LinearLayout parent,String name,String... items) {
        label(parent,name);
        var s=new Spinner(getContext()); s.setContentDescription(name);
        var adapter=new ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_item,items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(adapter); s.setMinimumHeight(dp(48)); add(parent,s); return s;
    }
    private EditText number(LinearLayout parent,String name) {
        if(name!=null) label(parent,name);
        var e=new EditText(getContext()); e.setSingleLine(); e.setSelectAllOnFocus(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        if(name!=null) e.setContentDescription(name);
        add(parent,e); return e;
    }

    /** Local mount–Home axes. Keep scale equal so diagonals show the actual geometry. */
    private final class PathView extends View {
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        List<LtfSimulation.Step> points;
        PathView(Context c) { super(c); setBackgroundColor(0xffe6f7fa); }
        void show(List<LtfSimulation.Step> next) { if(points!=next) { points=next; invalidate(); } }
        protected void onDraw(Canvas c) {
            if(points==null || points.isEmpty()) return;
            double h=points.get(0).range(),right=0,left=0,top=h;
            for(var p:points) {
                right=Math.max(right,p.cw()); left=Math.min(left,p.cw()); top=Math.max(top,h+p.out());
            }
            float scale=(float)Math.min((getHeight()-dp(46))/top,(getWidth()-dp(72))/Math.max(1,right-left));
            float x0=getWidth()/2f-(float)(right+left)*scale/2,y0=getHeight()-dp(23);
            ink.setColor(0xff52676b); ink.setTextSize(dp(12)); ink.setStrokeWidth(dp(1));
            ink.setTextAlign(Paint.Align.CENTER);
            c.drawLine(x0,y0,x0,y0-(float)h*scale,ink);
            c.drawText("Mount",x0,y0+dp(16),ink);
            c.drawText("ACW",dp(23),dp(16),ink);
            c.drawText("CW",getWidth()-dp(20),dp(16),ink);
            var end=points.get(points.size()-1);
            ink.setColor(0xffa95214);
            c.drawLine(x0,y0,x0+(float)end.cw()*scale,y0-(float)(h+end.out())*scale,ink);
            float px=x0,py=y0-(float)h*scale;
            ink.setStrokeWidth(dp(2));
            for(int i=0;i<points.size();i++) {
                var p=points.get(i);
                float x=x0+(float)p.cw()*scale,y=y0-(float)(h+p.out())*scale;
                ink.setColor(0xff186a68);
                c.drawLine(px,py,x,y,ink);
                boolean last=i==points.size()-1;
                ink.setColor(last?0xffaa4700:0xff103d55);
                c.drawCircle(x,y,dp(last?5:3),ink);
                boolean atHome=p.cw()==0 && p.out()==0;
                c.drawText(i==0?"H":atHome?"H · "+i:Integer.toString(i),x,y-dp(7),ink);
                px=x; py=y;
            }
        }
    }
}
