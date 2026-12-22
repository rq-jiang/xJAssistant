package com.acme.support.application;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HandoffIntentTest {
    @Test void distinguishRequestsFromPolicyAndRefusal(){
        for(String text:new String[]{"不要转人工","人工客服工作时间","好","取消转人工","人工客服收费吗"})
            assertNull(ChatService.handoffIntent(text));
        assertEquals("GENERAL",ChatService.handoffIntent("帮我找人工"));
        assertEquals("AFTERCARE",ChatService.handoffIntent("请人工核实刚才那笔申请"));
        assertEquals("PROGRESS",ChatService.handoffIntent("刚才断网了，到底申请成功了吗？"));
    }
}
