package com.acme.support.orders;

import com.acme.support.access.AccessScope;
import com.acme.support.aftercare.ReturnEligibility;
import com.acme.support.aftercare.ReturnEligibility.Item;
import com.acme.support.domain.ChatMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import java.time.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import static com.acme.support.orders.OrderClient.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerAgentTest {
    final AccessScope scope=new AccessScope(UUID.randomUUID(),UUID.randomUUID(),1,1,Set.of());
    final UUID session=UUID.randomUUID();
    final OrderClient orders=mock(OrderClient.class);
    final ReturnEligibility returns=mock(ReturnEligibility.class);
    final AgentPlanner planner=mock(AgentPlanner.class);
    final Clock clock=mock(Clock.class);
    final Instant now=Instant.parse("2026-12-28T00:00:00Z");
    CustomerAgent agent;
    Order order(String id){return new Order("ORD-"+id,Status.已签收,now,now);}
    Item item(String id){return new Item(id,"模拟衬衫",1,now.plusSeconds(10).toEpochMilli(),"OK");}
    CustomerAgent.Task parse(String s){return agent.classify(s,List.of(),scope,session,"login");}

    @BeforeEach void setup(){
        when(orders.enabled()).thenReturn(true);
        when(clock.instant()).thenReturn(now);
        when(planner.plan(anyBoolean(),anyBoolean())).thenAnswer(inv->new AgentPlanner.Plan("rules",AgentPlanner.rules(inv.getArgument(0))));
        agent=new CustomerAgent(planner,orders,returns,clock);
    }

    @Test void intent(){
        for(String s:List.of("物流到哪了","一般订单能退吗","帮我申请退货","订单能退吗，立即退货","查询订单"))
            assertNull(parse(s));
        for(String n:List.of("12","12345","1111和2222","ORD-1111","尾号","12345678901234567","A1110"))
            assertTrue(parse("订单"+n+"能退吗").invalid(),n);
        assertEquals("0011",parse("尾号００１１物流还能退吗").number());
        assertEquals("双肩包",parse("查一下双肩包到哪了，如果签收了还能退吗？").product());
        verifyNoInteractions(planner,returns);
    }

    @Test void followOnlyLastAuthorizedOption(){
        when(orders.orders(eq(scope),anyLong())).thenReturn(List.of(order("551101"),order("551102")));
        when(returns.read(eq(scope),anyLong())).thenReturn(List.of(item("1101"),item("1102")));
        var result=agent.execute(parse("查衬衫物流能退吗"),scope);
        assertTrue(result.text().contains("1101、1102"));
        var last=new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,result.text(),now);
        var h=List.of(last);
        agent.remember(scope,session,"login",last.id(),result);
        assertTrue(agent.classify("尾号1101",h,scope,session,"login").shipping());
        assertNull(agent.classify("1103",h,scope,session,"login"));
        assertNull(agent.classify("1101",h,scope,session,"new"));
        assertNull(agent.classify("1101",h,scope,UUID.randomUUID(),"login"));
        assertNull(agent.classify("1101",List.of(last,new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,"好",now)),scope,session,"login"));
        for(var other:List.of(new AccessScope(scope.tenantId(),UUID.randomUUID(),1,1,Set.of()),
                new AccessScope(UUID.randomUUID(),scope.userId(),1,1,Set.of())))
            assertNull(agent.classify("1101",h,other,session,"login"));
        when(clock.instant()).thenReturn(now.plusSeconds(900));
        assertNull(agent.classify("1101",h,scope,session,"login"));
        verify(orders,never()).shipments(any(),any(),anyLong());
    }

    @Test void rejectConflicts(){
        when(orders.orders(eq(scope),anyLong())).thenReturn(List.of(order("551101"),order("661101")));
        assertTrue(agent.execute(parse("订单551101物流能退吗"),scope).text().contains("重复"));
        verifyNoInteractions(returns);
        when(orders.orders(eq(scope),anyLong())).thenReturn(List.of(order("551101")));
        when(returns.read(eq(scope),anyLong())).thenReturn(List.of(item("1101"),item("1101")));
        assertTrue(agent.execute(parse("订单1101物流能退吗"),scope).text().contains("多件"));
        for(String q:List.of("查鞋子物流能退吗","订单661101物流能退吗"))
            assertTrue(agent.execute(parse(q),scope).text().contains("未找到"));
        verify(orders,never()).shipments(any(),any(),anyLong());
    }

    @Test void oneDeadlineAndReverseOrder(){
        when(planner.plan(true,true)).thenReturn(new AgentPlanner.Plan("ollama",List.of("list_orders","track_shipment","return_eligibility")));
        var o=order("551101");
        when(orders.orders(eq(scope),anyLong())).thenReturn(List.of(o));
        when(returns.read(eq(scope),anyLong())).thenReturn(List.of(item("1101")));
        when(clock.instant()).thenReturn(now.plusSeconds(10));
        assertTrue(agent.execute(parse("订单1101物流能退吗"),scope).text().contains("暂不可申请"));
        var seq=inOrder(orders,returns);
        var limit=org.mockito.ArgumentCaptor.forClass(Long.class);
        seq.verify(orders).orders(eq(scope),limit.capture());
        seq.verify(orders).shipments(scope,o,limit.getValue());
        seq.verify(returns).read(scope,limit.getValue());
        seq.verifyNoMoreInteractions();
    }

    @Test void cancellationStopsTools(){
        when(orders.orders(eq(scope),anyLong())).thenAnswer(i->{Thread.currentThread().interrupt();return List.of(order("551101"));});
        try {assertThrows(CancellationException.class,()->agent.execute(parse("订单1101物流能退吗"),scope));}
        finally {Thread.interrupted();}
        verifyNoInteractions(returns);
        verify(orders,never()).shipments(any(),any(),anyLong());
    }

    @Test void validateWholePlan() throws Exception {
        var p=new AgentPlanner("http://127.0.0.1:11434","qwen3.5:4b");
        String valid="""
            {"done":true,"message":{"tool_calls":[
            {"function":{"name":"list_orders","arguments":{}}},
            {"function":{"name":"return_eligibility","arguments":{}}},
            {"function":{"name":"track_shipment","arguments":{}}}]}}
            """;
        assertEquals(AgentPlanner.rules(true),p.validate(valid.getBytes(),true,false));
        for(String bad:List.of(valid.replace("true","false"),valid.replace("list_orders","submit"),
                valid.replace("track_shipment","list_orders"),valid.replace("{}","{\"owner\":1}"),
                valid.replace("true","true,\"done_reason\":\"length\"")," ".repeat(65536)+valid,
                valid.replace("list_orders","temp").replace("track_shipment","list_orders").replace("temp","track_shipment")))
            assertTrue(p.validate(bad.getBytes(),true,true).isEmpty());
        assertTrue(p.validate(valid.getBytes(),false,false).isEmpty());
        for(String bad:List.of(valid+"{}",valid.replace("true","true,\"done\":true"),"{"))
            assertThrows(java.io.IOException.class,()->p.validate(bad.getBytes(),true,true));
    }

    @Test void disabledAndRemoteRejected(){
        for(String url:List.of("http://example.org:11434","http://127.0.0.1:65536","http://127.0.0.1:1/redirect"))
            assertThrows(IllegalArgumentException.class,()->new AgentPlanner(url,"local"));
        assertThrows(IllegalArgumentException.class,()->new CustomerAgent(planner,mock(OrderClient.class),returns));
    }
}
