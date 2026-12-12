package au.com.gildo.fm;

import java.util.HashSet;
import java.util.Set;

/** Ground-unit event records share the GPS socket but have an independent identity and clock. */
final class LoRaEvents {
    record Key(long device,long boot,long number) {}
    record Event(String type,Key key,long senderMs) {}
    interface Listener {
        void received(String line,long at,Event event,String disposition);
    }
    private final Set<Key> seen=new HashSet<>();

    boolean dispatch(String line,long at,Listener listener) {
        String wire=line.trim();
        if(!wire.startsWith("RX,EVENT,") && !wire.equals("RX,EVENT")) return false;
        String[] fields=wire.split(",",-1);
        Event event=null;
        String disposition="malformed";
        if(fields.length==7 && fields[2].matches("[A-Z][A-Z0-9_]*")) {
            try {
                Key key=new Key(counter(fields[3]),counter(fields[4]),counter(fields[5]));
                event=new Event(fields[2],key,counter(fields[6]));
                if(!seen.add(key)) disposition="duplicate";
                else disposition=switch(event.type()) {
                    case "SINGLE_TAP" -> "single_tap";
                    case "DOUBLE_TAP" -> "double_tap";
                    default -> "unknown_type";
                };
            } catch(NumberFormatException invalid) {
                // Invalid events never reserve an event number or enter the GPS parser.
            }
        }
        if(listener!=null) listener.received(wire,at,event,disposition);
        return true;
    }

    private static long counter(String text) {
        if(!text.matches("[0-9]{1,10}")) throw new NumberFormatException(text);
        long value=Long.parseLong(text);
        if(value>0xffffffffL) throw new NumberFormatException(text);
        return value;
    }
}
