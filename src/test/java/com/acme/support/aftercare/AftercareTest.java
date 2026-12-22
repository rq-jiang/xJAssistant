package com.acme.support.aftercare;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AftercareTest {
    @Test void cutoffIsExclusiveAndQuantityCannotExceedBusinessLimit(){
        long end=168L*3600000;
        var item=new SyntheticService.Item(UUID.randomUUID(),"1234","衬衫","RETURN",2,1,1,end,"OK");
        assertTrue(Aftercare.eligible(item,2,end-1));
        assertFalse(Aftercare.eligible(item,2,end));
        assertFalse(Aftercare.eligible(item,0,end-1));
        assertFalse(Aftercare.eligible(item,3,end-1));
    }

    @Test void requireIsolationAndIndependentCredentials(){
        var env=new MockEnvironment();
        var json=new ObjectMapper();
        String read="a".repeat(64),write="b".repeat(64),url="http://127.0.0.1:12345";
        assertFalse(new SyntheticService("","","",false,env,json).active());
        assertThrows(IllegalArgumentException.class,()->new SyntheticService(url,read,write,true,env,json));
        env.setActiveProfiles("synthetic-evaluation");
        assertThrows(IllegalArgumentException.class,()->new SyntheticService(url,read,read,true,env,json));
        assertThrows(IllegalArgumentException.class,()->new SyntheticService("http://example.org",read,write,true,env,json));
        assertFalse(new SyntheticService(url,read,write,false,env,json).writable());
    }
}
