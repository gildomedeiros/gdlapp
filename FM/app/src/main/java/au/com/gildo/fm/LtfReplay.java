package au.com.gildo.fm;

import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Replays LTF receiver inputs on the original receipt clock. */
final class LtfReplay {
    private record Input(long received, LoRaTelemetry fix, String rejection, boolean reset, boolean freezeCoordinates, Long deviceId) {}
    record Run(String id, String path, long wall, long origin, long duration, Integer side,
               SessionArchive.Geometry geometry, List<Input> inputs) {
        int count() { return inputs.size(); }
    }

    static List<Run> load(List<SessionArchive.Entry> files, BooleanSupplier active, GoTo.Trace log) throws IOException {
        var runs = new HashMap<String, Run>();
        for (var file : files) {
            if (!active.getAsBoolean()) throw new InterruptedIOException("Replay stopped");
            String name = file.path().substring(file.path().lastIndexOf('/') + 1);
            if (!name.startsWith("LTF-") || !name.endsWith(".jsonl")) continue;
            try (var input = file.input().open();
                 var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8), 65536)) {
                var fixes = new ArrayList<Input>();
                JSONObject header = null;
                long end = -1;
                int malformed = 0;
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!active.getAsBoolean()) throw new InterruptedIOException("Replay stopped");
                    if (!line.contains("\"ltf_start\"") && !line.contains("\"gpf_raw\"")
                            && !line.contains("\"gpf_reset\"") && !line.contains("\"ltf_input_end\"")) continue;
                    try {
                        var event = new JSONObject(line);
                        switch (event.getString("event")) {
                            case "ltf_start" -> header = event;
                            case "gpf_raw" -> fixes.add(decode(event));
                            case "gpf_reset" -> fixes.add(new Input(event.getLong("elapsedMs"), null, null, true, false, null));
                            case "ltf_input_end" -> end = event.getLong("elapsedMs");
                        }
                    } catch (Exception bad) { malformed++; }
                }
                if (header == null || fixes.stream().noneMatch(f -> f.fix != null)) {
                    log.event("ltf_replay_file_skipped", "file", file.path(), "reason", "No LTF header or valid fixes", "malformed", malformed);
                    continue;
                }
                fixes.sort(Comparator.comparingLong(Input::received));
                long first = fixes.get(0).received;
                long origin = Math.min(first, header.optLong("elapsedMs", first));
                long duration = Math.max(end, fixes.get(fixes.size() - 1).received + 250) - origin;
                Integer side = null;
                int recorded = header.optInt("initialSide", 0);
                if (Math.abs(recorded) == 1) side = recorded;
                else if (header.has("signedLeadM")) {
                    double lead = header.optDouble("signedLeadM", 0);
                    if (lead != 0) side = lead > 0 ? 1 : -1;
                }
                SessionArchive.Geometry geometry = null;
                if (header.has("settings")) try {
                    geometry = SessionArchive.Geometry.header(header.getJSONArray("settings"));
                    geometry.validateRange();
                } catch (Exception invalid) {
                    log.event("ltf_replay_geometry_fallback", "file", file.path(), "reason", invalid.toString());
                    geometry = null;
                }
                String id = header.getString("run");
                var run = new Run(id, file.path(), header.optLong("wallTimeMs", header.optLong("elapsedMs", 0)), origin, duration,
                    side, geometry, List.copyOf(fixes));
                runs.merge(id, run, (a,b) -> b.count() > a.count() ? b : a);
                log.event("ltf_replay_file", "file", file.path(), "inputs", fixes.size(), "malformed", malformed);
            } catch (InterruptedIOException stopped) { throw stopped; }
            catch (Exception bad) {
                log.event("ltf_replay_file_skipped", "file", file.path(), "reason", bad.toString());
            }
        }
        return runs.values().stream().sorted(Comparator.comparingLong(Run::wall).thenComparing(Run::path)).toList();
    }

    private static Input decode(JSONObject event) throws Exception {
        long at = event.getLong("receivedMs");
        String reason = event.isNull("rejection") ? null : event.getString("rejection");
        boolean freeze = event.optBoolean("freezeGpsCoordinates", false);
        Long deviceId = LoRaTelemetry.optionalCounter(event.optString("deviceId", ""));
        if (reason != null || event.isNull("packet")) return new Input(at, null, reason, false, freeze, deviceId);
        long sender = event.optLong("senderMs", at) & 0xffffffffL;
        var fix = LoRaTelemetry.parse("RX,GPS," + event.getLong("packet") + "," + sender + ","
            + event.getDouble("latitude") + "," + event.getDouble("longitude") + ",1,0,0,0,0");
        return new Input(at, fix, null, false, freeze, deviceId);
    }

    private final Run run;
    private final long start;
    private int index;

    LtfReplay(Run run, long start) {
        this.run = run;
        this.start = start;
    }

    void read(long now, Gpf gps) {
        while (index < run.inputs.size()) {
            Input fix = run.inputs.get(index);
            long due = start + fix.received - run.origin;
            if (due > now) return;
            index++;
            if (fix.reset) gps.reset();
            else gps.observe(fix.fix, due, fix.rejection, fix.freezeCoordinates, fix.deviceId);
        }
    }

    boolean finished(long now) {
        return index == run.inputs.size() && now - start >= run.duration;
    }
}
