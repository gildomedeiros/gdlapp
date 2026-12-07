package au.com.gildo.fm;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Expandable setup rows. All actions in each row belong to the existing FM controls. */
final class FieldSetupTimeline {
    enum Step {
        LORA("Connect to LoRa"), GTI("Connect to GTi"), SX("Connect to SX"),
        MOUNT("Mount coordinates"), LANDMARK("Landmark coordinates"),
        CALIBRATE("Calibrate here"), TILT("Adjust tilt"), LTF("LTF");
        final String title;
        Step(String title) { this.title=title; }
    }
    private record Row(LinearLayout header,TextView symbol,TextView status,TextView chevron,LinearLayout body) {}
    private final java.util.EnumMap<Step,Row> rows=new java.util.EnumMap<>(Step.class);
    private final Context context;
    private int expanded;

    FieldSetupTimeline(LinearLayout parent,int openRows) {
        context=parent.getContext();
        expanded=openRows;
        for(Step step:Step.values()) {
            LinearLayout header=new LinearLayout(context);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(6),dp(4),dp(10),dp(4));
            header.setMinimumHeight(dp(52));
            header.setFocusable(true);
            parent.addView(header);
            TextView symbol=label(header,"",18);
            symbol.setGravity(Gravity.CENTER);
            symbol.setMinWidth(dp(32));
            LinearLayout names=new LinearLayout(context);
            names.setOrientation(LinearLayout.VERTICAL);
            header.addView(names,new LinearLayout.LayoutParams(0,-2,1));
            TextView title=label(names,(step.ordinal()+1)+"  "+step.title,16);
            title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
            TextView status=label(names,"",14);
            TextView chevron=label(header,"",24);
            LinearLayout body=new LinearLayout(context);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(18),0,dp(4),dp(6));
            parent.addView(body);
            Row row=new Row(header,symbol,status,chevron,body);
            rows.put(step,row);
            show(step);
            header.setOnClickListener(v->{expanded^=1<<step.ordinal(); show(step);});
            View divider=new View(context);
            divider.setBackgroundColor(0xffc6cdd1);
            parent.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        }
    }
    private int dp(int value) { return Math.round(context.getResources().getDisplayMetrics().density*value); }
    private TextView label(LinearLayout parent,String text,int size) {
        TextView view=new TextView(context);
        view.setTextSize(size);
        view.setText(text);
        parent.addView(view);
        return view;
    }
    int expanded() { return expanded; }
    LinearLayout body(Step step) { return rows.get(step).body; }
    private void show(Step step) {
        Row row=rows.get(step);
        boolean open=(expanded & (1<<step.ordinal()))!=0;
        row.body.setVisibility(open?View.VISIBLE:View.GONE);
        row.chevron.setText(open?"⌄":"›");
    }
    void display(ConnectionFlag... states) {
        boolean next=true;
        for(Step step:Step.values()) {
            ConnectionFlag flag=states[step.ordinal()];
            boolean done=flag.level()==ConnectionFlag.Level.GOOD;
            boolean failed=flag.level()==ConnectionFlag.Level.FAILED;
            String icon=done?"✓":failed?"!":next?"▶":"○";
            int color=done?0xff187647:failed?0xffb33926:next?0xff236fc1:0xff707d88;
            Row row=rows.get(step);
            if(!TextUtils.equals(row.symbol.getText(),icon) || row.symbol.getCurrentTextColor()!=color) {
                row.symbol.setText(icon);
                row.symbol.setTextColor(color);
            }
            if(!TextUtils.equals(row.status.getText(),flag.label())) row.status.setText(flag.label());
            next=next && done;
        }
    }
}
