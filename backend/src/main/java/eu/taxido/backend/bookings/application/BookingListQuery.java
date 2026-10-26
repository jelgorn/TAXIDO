package eu.taxido.backend.bookings.application;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

public record BookingListQuery(Scope scope,int limit,Cursor cursor) {
    public enum Scope {ACTIVE,HISTORY}
    public static BookingListQuery parse(String scope,String limit,String cursor) {
        try {
            var selected=scope==null?Scope.ACTIVE:Scope.valueOf(scope);
            if(limit!=null && !limit.matches("[1-9][0-9]?")) throw invalid();
            int size=limit==null?20:Integer.parseInt(limit);
            if(size>50) throw invalid();
            return new BookingListQuery(selected,size,cursor==null?null:Cursor.parse(cursor));
        } catch(IllegalArgumentException e) {throw invalid();}
    }
    public static BookingException invalid() {return new BookingException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Booking list parameters are invalid.");}
    /** Versioned opaque keyset position; never an owner or authorization credential. */
    public record Cursor(Instant createdAt,UUID bookingId) {
        public String encode() {
            var bytes=ByteBuffer.allocate(29).put((byte)1).putLong(createdAt.getEpochSecond()).putInt(createdAt.getNano())
                    .putLong(bookingId.getMostSignificantBits()).putLong(bookingId.getLeastSignificantBits()).array();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
        static Cursor parse(String value) {
            if(!value.matches("[A-Za-z0-9_-]{39}")) throw invalid();
            try {
                var bytes=ByteBuffer.wrap(Base64.getUrlDecoder().decode(value));
                if(bytes.remaining()!=29 || bytes.get()!=1) throw invalid();
                long seconds=bytes.getLong();int nanos=bytes.getInt();
                if(nanos<0 || nanos>=1_000_000_000 || nanos%1000!=0) throw invalid();
                var at=Instant.ofEpochSecond(seconds,nanos);
                if(at.isBefore(Instant.parse("0001-01-01T00:00:00Z")) || !at.isBefore(Instant.parse("+10000-01-01T00:00:00Z"))) throw invalid();
                var result=new Cursor(at,new UUID(bytes.getLong(),bytes.getLong()));
                if(!result.encode().equals(value)) throw invalid();
                return result;
            } catch(IllegalArgumentException | DateTimeException e) {throw invalid();}
        }
        @Override public String toString() {return "BookingListCursor[redacted]";}
    }
}
