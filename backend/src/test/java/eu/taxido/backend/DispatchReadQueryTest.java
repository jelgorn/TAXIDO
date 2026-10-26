package eu.taxido.backend;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import eu.taxido.backend.dispatch.application.DispatchReadQuery;
import eu.taxido.backend.dispatch.application.DispatchException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DispatchReadQueryTest {
    @Test void bothFormatsAreCanonicalBoundedAndDifferent() {
        var at=Instant.parse("2026-10-26T10:00:00.123456Z");var id=UUID.randomUUID();
        for(boolean queue:new boolean[]{true,false}) {
            String cursor=DispatchReadQuery.encode(queue?at:null,id);
            var query=DispatchReadQuery.parse("50",cursor,queue);assertThat(query.after()).isEqualTo(id);assertThat(query.createdAt()).isEqualTo(queue?at:null);
            assertThat(DispatchReadQuery.parse(null,null,queue).limit()).isEqualTo(20);
            assertThatThrownBy(()->DispatchReadQuery.parse(null,cursor,!queue)).isInstanceOf(DispatchException.class);
            for(String limit:new String[]{"0","51","-1","01","+1",""," 20","20.0","99999999999"})assertThatThrownBy(()->DispatchReadQuery.parse(limit,null,queue)).isInstanceOf(DispatchException.class);
            for(String bad:new String[]{"","bad","a".repeat(10000),cursor+"="})assertThatThrownBy(()->DispatchReadQuery.parse(null,bad,queue)).isInstanceOf(DispatchException.class);
            String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
            String alias=cursor.substring(0,cursor.length()-1)+alphabet.charAt(alphabet.indexOf(cursor.charAt(cursor.length()-1))+1);
            assertThat(Base64.getUrlDecoder().decode(alias)).isEqualTo(Base64.getUrlDecoder().decode(cursor));
            assertThatThrownBy(()->DispatchReadQuery.parse(null,alias,queue)).isInstanceOf(DispatchException.class);
        }
        var original=Base64.getUrlDecoder().decode(DispatchReadQuery.encode(at,id));
        for(int mode=0;mode<4;mode++) {
            var bytes=original.clone();if(mode==0)bytes[0]=9;if(mode==1)ByteBuffer.wrap(bytes).putInt(9,1);if(mode==2)ByteBuffer.wrap(bytes).putLong(1,Long.MAX_VALUE);if(mode==3)ByteBuffer.wrap(bytes).putInt(9,-1);
            String cursor=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            assertThatThrownBy(()->DispatchReadQuery.parse(null,cursor,true)).isInstanceOf(DispatchException.class);
        }
    }
}
