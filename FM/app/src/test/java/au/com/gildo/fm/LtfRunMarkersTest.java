package au.com.gildo.fm;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class LtfRunMarkersTest {
    @Test public void markerUsesButtonTimeAndWritesExactlyOnceOnSave() {
        var markers=new LtfRunMarkers();
        var marker=markers.begin(100,200);
        markers.begin(110,210); // Cancelled dialog.
        assertFalse(marker.save("  "));
        assertTrue(marker.save("Tap at the peak"));
        assertFalse(marker.save("again"));
        markers.close();
        var rows=new ArrayList<List<?>>();
        GoTo.Trace log=(event,fields)->{assertEquals("ltf_test_marker",event); rows.add(List.of(fields));};
        markers.drain(log); markers.drain(log);
        assertEquals(List.of(List.of("markedAtMs",100L,"wallTimeMs",200L,"description","Tap at the peak")),rows);
    }

    @Test public void draftFromEndedRunCannotWriteIntoAnotherRun() {
        var first=new LtfRunMarkers();
        var draft=first.begin(10,20);
        first.close();
        assertNull(first.begin(30,40));
        assertFalse(draft.save("late"));
        var next=new LtfRunMarkers();
        first.drain((e,v)->fail(e)); next.drain((e,v)->fail(e));
    }
}
