package com.acme.support.handoff;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class HandoffTest {
    @Test void neverRegressOrRejectAnExistingTicket(){
        for(String state:new String[]{"SENDING","UNKNOWN","ACCEPTED","TAKEN","RESOLVED","REJECTED"}){
            assertFalse(HandoffService.advance(state,"DRAFT"));
            assertFalse(HandoffService.advance("RESOLVED",state));
            assertFalse(HandoffService.advance("REJECTED",state));
        }
        assertFalse(HandoffService.advance("TAKEN","ACCEPTED"));
        assertFalse(HandoffService.advance("ACCEPTED","REJECTED"));
        assertTrue(HandoffService.advance("UNKNOWN","RESOLVED"));
        assertTrue(HandoffService.advance("ACCEPTED","TAKEN"));
        assertTrue(HandoffService.advance("TAKEN","RESOLVED"));
    }

    @Test void isolatedCredentialsAndExactPayload() throws Exception {
        var env=new MockEnvironment();
        var mapper=new ObjectMapper();
        String url="http://127.0.0.1:9090",read="1".repeat(64),write="2".repeat(64);
        assertThrows(IllegalArgumentException.class,()->new TicketClient(url,read,write,true,env,mapper));
        env.setActiveProfiles("synthetic-evaluation");
        assertThrows(IllegalArgumentException.class,()->new TicketClient(url,read,read,true,env,mapper));
        assertThrows(IllegalArgumentException.class,()->new TicketClient(url+"/redirect",read,write,true,env,mapper));
        assertThrows(IllegalArgumentException.class,()->new TicketClient("https://example.org",read,write,true,env,mapper));
        var payload=new TicketClient.Payload(UUID.randomUUID(),TicketClient.Category.GENERAL,1,"客户请求人工协助",null);
        assertFalse(mapper.writeValueAsString(payload).contains("reference"));
        var disabled=new TicketClient(url,read,write,false,env,mapper);
        assertThrows(IllegalStateException.class,()->disabled.exchange("demo",payload,true));
    }
}
