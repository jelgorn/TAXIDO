package eu.taxido.backend.dispatch.application;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** Separate versioned cursor formats bind a position to queue or candidate traversal. */
public record DispatchReadQuery(int limit,Instant createdAt,UUID after) {
    public static DispatchReadQuery parse(String limit,String cursor,boolean queue) {
        try {
            if(limit!=null && !limit.matches("[1-9][0-9]?")) throw invalid();
            int size=limit==null?20:Integer.parseInt(limit);
            if(size>50) throw invalid();
            if(cursor==null) return new DispatchReadQuery(size,null,null);
            if(!cursor.matches(queue?"[A-Za-z0-9_-]{39}":"[A-Za-z0-9_-]{23}")) throw invalid();
            var bytes=ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor));
            if(bytes.get()!=(queue?1:2)) throw invalid();
            Instant at=null;
            if(queue) {
                long seconds=bytes.getLong();int nanos=bytes.getInt();
                if(nanos<0 || nanos>=1_000_000_000 || nanos%1000!=0) throw invalid();
                at=Instant.ofEpochSecond(seconds,nanos);
                if(at.isBefore(Instant.parse("0001-01-01T00:00:00Z")) || !at.isBefore(Instant.parse("+10000-01-01T00:00:00Z"))) throw invalid();
            }
            UUID id=new UUID(bytes.getLong(),bytes.getLong());
            if(!encode(at,id).equals(cursor)) throw invalid();
            return new DispatchReadQuery(size,at,id);
        } catch(IllegalArgumentException | DateTimeException e) {throw invalid();}
    }
    public static String encode(Instant at,UUID id) {
        var bytes=ByteBuffer.allocate(at==null?17:29).put((byte)(at==null?2:1));
        if(at!=null) bytes.putLong(at.getEpochSecond()).putInt(at.getNano());
        bytes.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array());
    }
    private static DispatchException invalid() {return new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Dispatch list parameters are invalid.");}
}
