package eu.taxido.backend;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.bookings.application.BookingListQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingListQueryTest {
    @Test void defaultsAndMicrosecondCursorRoundTrip() {
        var defaults=BookingListQuery.parse(null,null,null);
        assertThat(defaults.scope()).isEqualTo(BookingListQuery.Scope.ACTIVE);assertThat(defaults.limit()).isEqualTo(20);
        var cursor=new BookingListQuery.Cursor(Instant.parse("2026-10-26T10:00:00.123456Z"),UUID.randomUUID());
        assertThat(cursor.encode()).hasSize(39);assertThat(BookingListQuery.parse("HISTORY","50",cursor.encode()).cursor()).isEqualTo(cursor);
        assertThat(cursor.toString()).doesNotContain(cursor.bookingId().toString(),"2026");
    }
    @ParameterizedTest @ValueSource(strings={"0","51","-1","9999999999999999","","01","+1"," 20","20.0"})
    void rejectsInvalidLimits(String limit) {assertThatThrownBy(()->BookingListQuery.parse(null,limit,null)).isInstanceOf(BookingException.class);}
    @ParameterizedTest @ValueSource(strings={"","ALL","active","WAITING_PAYMENT","HISTORY ","' OR TRUE"})
    void rejectsUnsupportedScope(String scope) {assertThatThrownBy(()->BookingListQuery.parse(scope,null,null)).isInstanceOf(BookingException.class);}
    @ParameterizedTest @ValueSource(strings={"","bad","%","a,b","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","A"})
    void rejectsMalformedCursor(String cursor) {assertThatThrownBy(()->BookingListQuery.parse(null,null,cursor)).isInstanceOf(BookingException.class);}
    @Test void rejectsWrongVersionPrecisionTimeAndNoncanonicalEncoding() {
        var original=Base64.getUrlDecoder().decode(new BookingListQuery.Cursor(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS),UUID.randomUUID()).encode());
        for(int mode=0;mode<4;mode++) {
            var bytes=original.clone();
            if(mode==0)bytes[0]=2;
            if(mode==1)ByteBuffer.wrap(bytes).putInt(9,1);
            if(mode==2)ByteBuffer.wrap(bytes).putLong(1,Long.MAX_VALUE);
            if(mode==3)ByteBuffer.wrap(bytes).putInt(9,-1);
            String cursor=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            assertThatThrownBy(()->BookingListQuery.parse(null,null,cursor)).isInstanceOf(BookingException.class);
        }
        assertThatThrownBy(()->BookingListQuery.parse(null,null,"a".repeat(10_000))).isInstanceOf(BookingException.class);
        String canonical=Base64.getUrlEncoder().withoutPadding().encodeToString(original),alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        String alias=canonical.substring(0,38)+alphabet.charAt(alphabet.indexOf(canonical.charAt(38))+1);
        assertThat(Base64.getUrlDecoder().decode(alias)).isEqualTo(original);
        assertThatThrownBy(()->BookingListQuery.parse(null,null,alias)).isInstanceOf(BookingException.class);
    }
}
