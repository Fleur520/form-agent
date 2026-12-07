package com.formagent.api;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class DocumentStorageTest {
    @Test void roundTrip(){
        String uri="data:image/png;base64,AAEC/w==";
        var payload=DocumentStorage.decode(uri);
        assertEquals("image/png",payload.media());
        assertArrayEquals(new byte[]{0,1,2,-1},payload.bytes());
        assertEquals(uri,DocumentStorage.encode(payload.media(),payload.bytes()));
        assertThrows(IllegalArgumentException.class,()->DocumentStorage.decode("data:text/html;base64,AA=="));
        assertThrows(IllegalArgumentException.class,()->DocumentStorage.decode("data:image/png;base64,AA"));
        assertEquals("合成报告",DocumentStorage.encode("text/plain",DocumentStorage.decode("合成报告").bytes()));
    }
}
