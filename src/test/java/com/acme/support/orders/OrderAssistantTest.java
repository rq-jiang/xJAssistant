package com.acme.support.orders;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.ChatMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderAssistantTest {
    private final AccessScope scope=new AccessScope(UUID.randomUUID(),UUID.randomUUID(),1,1,Set.of());
    private final UUID session=UUID.randomUUID();
    private final OrderClient client=mock(OrderClient.class);
    private final OrderAssistant service=new OrderAssistant(client);
    private OrderAssistant.Request parse(String text){return service.classify(text,List.of(),scope,session,"login");}

    @Test void chatAftercareOnlyGuidesTheOwner(){
        assertNull(parse("退货规则是什么"));
        assertNull(parse("签收后退货制度要求七天内申请退货，有效期限以订单资格为准吗？"));
        assertTrue(parse("按退货制度帮我申请退货").write());
        assertEquals("【模拟订单】退货咨询",parse("我想退模拟衬衫").label());
        assertEquals("退货",parse("这个双肩包我想退").aftercare());
        assertTrue(parse("取消退货申请").aftercare()==null);
        assertEquals("换货",parse("尾号1101我要换货").aftercare());
        assertTrue(service.answer(parse("申请售后"),scope).text().contains("未提交"));
        when(client.enabled()).thenReturn(true);
        var now=Instant.now();
        var order=new OrderClient.Order("ORD-551101",OrderClient.Status.已签收,now,now);
        when(client.orders(any(),anyLong())).thenReturn(List.of(order));
        assertTrue(service.answer(parse("我要退ORD-551101"),scope).text().contains("请核对"));
        assertFalse(service.answer(parse("我要退ORD-991101"),scope).text().contains("请核对要办理"));
    }

    @Test void disabledAndReadOnly(){
        assertNull(parse("一般多久发货？"));
        assertNull(parse("如何申请退款？"));
        assertTrue(service.answer(parse("我要退款"),scope).text().contains("未执行"));
        assertTrue(service.answer(parse("查订单 ORD-121212"),scope).text().contains("未开通"));
        verify(client,never()).orders(any(),anyLong());
    }

    @Test void scopeAndLoginAreRequiredForContinuation(){
        var reply=new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,"【模拟订单】尾号 1111",Instant.now());
        service.remember(scope,session,"first",reply.id(),"ORD-551111");
        assertEquals("ORD-551111",service.classify("查物流",List.of(reply),scope,session,"first").previous());
        assertNull(service.classify("查物流",List.of(reply),scope,session,"second").previous());
        assertNull(service.classify("查物流",List.of(reply),scope,UUID.randomUUID(),"first").previous());
        assertNull(service.classify("查物流",List.of(reply),new AccessScope(UUID.randomUUID(),scope.userId(),1,1,Set.of()),session,"first").previous());
    }

    @Test void sameSuffixCannotSelectAndFullNumberIsMasked(){
        var now=Instant.now();
        when(client.enabled()).thenReturn(true);
        when(client.orders(eq(scope),anyLong())).thenReturn(List.of(
                new OrderClient.Order("ORD-121111",OrderClient.Status.已发货,now,now),
                new OrderClient.Order("ORD-341111",OrderClient.Status.已发货,now,now)));
        var choice=service.answer(parse("尾号1111的物流"),scope);
        assertNull(choice.id());
        assertTrue(choice.text().contains("请用尾号"));
        verify(client,never()).shipments(any(),any(),anyLong());
        var selected=service.answer(parse("订单 ORD-121111"),scope);
        assertEquals("ORD-121111",selected.id());
        assertFalse(selected.text().contains("121111"));
    }

    @Test void rejectExternalOrUnscoped(){
        var env=new MockEnvironment();
        var token="a".repeat(32);
        var json=new ObjectMapper();
        assertThrows(IllegalArgumentException.class,()->new OrderClient(true,"http://127.0.0.1:1234",token,env,json));
        env.setActiveProfiles("synthetic-evaluation");
        for(var address:List.of("http://example.org:80","http://127.0.0.1:1234@external","http://127.0.0.1:70000"))
            assertThrows(IllegalArgumentException.class,()->new OrderClient(true,address,token,env,json));
    }
}
