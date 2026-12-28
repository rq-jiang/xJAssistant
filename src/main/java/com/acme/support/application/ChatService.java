package com.acme.support.application;

import com.acme.support.access.*;
import com.acme.support.orders.OrderAssistant;
import com.acme.support.orders.CustomerAgent;
import com.acme.support.diagnostics.Diagnostics;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.ChatSession;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class ChatService {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Value("${hof.write:false}")
    private boolean handoffEnabled;

    static String handoffIntent(String input){
        String text=input.replaceAll("\\s+","");
        if(text.matches(".*(不要|不想|不用|无需|别|取消|时间|几点|怎么转|如何转|收费|上班|规则).*"))return null;
        if(text.matches(".*(申请成功了吗|申请成功了没|申请进度|申请结果|售后进度).*")&&!text.contains("人工"))
            return "PROGRESS";
        if(!text.matches(".*(找人工|转人工|叫人工|联系人工|人工客服|找客服|请人工|人工核实|^人工$).*"))return null;
        return text.matches(".*(刚才|那笔|这笔|售后|退货|换货|申请).*")?"AFTERCARE":"GENERAL";
    }

    private static final String GREETING_REPLY = "你好！我是企业智能客服，请问有什么可以帮您？";
    private static final Set<String> GREETINGS = Set.of(
            "你好", "您好", "你们好", "嗨", "哈喽", "hello", "hi", "hey",
            "早上好", "上午好", "中午好", "下午好", "晚上好", "在吗"
    );

    private final ChatSessionStore store;
    private final AnswerProvider answerProvider;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final AccessService access;
    private final HistoryAccess history;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private CustomerAgent agent;
    private final OrderAssistant orders;
    public ChatService(OrderAssistant orders,AccessService access, HistoryAccess history, ChatSessionStore store, AnswerProvider answerProvider, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.orders=orders;
        this.access=access; this.history=history;
        this.store=store;
        this.answerProvider=answerProvider;
        this.metrics=metrics;
    }

    public AccessScope snapshot(UUID ownerId,UUID tenantId) { return access.snapshot(tenantId,ownerId); }
    public List<ChatSession> sessions(AccessScope scope) {
        return store.findAll(scope.userId(),scope.tenantId()).stream().map(s->history.project(s,scope).view()).toList();
    }
    public ChatSession create(UUID ownerId, UUID tenantId) {
        snapshot(ownerId,tenantId);
        Instant now=Instant.now();
        return store.save(new ChatSession(UUID.randomUUID(), ownerId, tenantId, "新对话", now, now));
    }
    private ChatSession raw(UUID id,AccessScope scope) {
        return store.find(id,scope.userId(),scope.tenantId()).orElseThrow(()->new SessionNotFoundException(id));
    }
    public ChatSession get(UUID id,AccessScope scope) { return history.project(raw(id,scope),scope).view(); }
    public ChatSession send(UUID id, UUID ownerId, UUID tenantId, String login, String text) {
        return stream(id,snapshot(ownerId,tenantId),login,text,ignored -> {});
    }

    public ChatSession stream(UUID id, AccessScope scope, String login, String text, Consumer<String> onToken) {
        UUID tenantId=scope.tenantId(),ownerId=scope.userId();
        ChatSession session=raw(id,scope);
        var projection=history.project(session,scope);
        Instant now=Instant.now();
        UUID messageId=UUID.randomUUID();
        long started=System.nanoTime();
        String intent=handoffEnabled?handoffIntent(text):null;
        var task=intent==null&&agent!=null?agent.classify(text,projection.context(),scope,id,login):null;
        var request=intent!=null||task!=null?null:orders.classify(text,projection.context(),scope,id,login);
        String visible=intent!=null?"【模拟工单】"+(intent.equals("PROGRESS")?"查售后进度":"请求人工"):task!=null?"【模拟订单】订单与退货资格查询":request==null?text:request.label();
        var question=new ChatMessage(messageId, ChatMessage.Role.USER, visible, now);
        session.add(question);
        if (session.messages().size()==1) session.title(visible.length()>80 ? visible.substring(0,80)+"…" : visible);
        session=store.save(session);
        try {
            AnswerProvider.AnswerResult answer;
            OrderAssistant.Reply business=null;
            CustomerAgent.Result combined=null;
            if(intent!=null){
                String prompt=intent.equals("PROGRESS")?"请查询原售后申请的进度，无需再次提交。":"请核对将移交的内容，只有您同意后才会提交模拟工单。";
                onToken.accept(prompt);
                answer=new AnswerProvider.AnswerResult("【模拟工单】"+prompt,List.of(),false,intent);
            }else if(task!=null){
                combined=agent.execute(task,scope);
                onToken.accept(combined.text());
                answer=new AnswerProvider.AnswerResult(combined.text(),List.of(),false,combined.suggestion());
            }else if(request!=null) {
                business=orders.answer(request,scope);
                onToken.accept(business.text());
                answer=new AnswerProvider.AnswerResult(business.text(),List.of(),false,business.suggestion());
            } else if (isGreeting(text)) {
                onToken.accept(GREETING_REPLY);
                answer=new AnswerProvider.AnswerResult(GREETING_REPLY, List.of());
            } else {
                var context=new java.util.ArrayList<>(projection.context());
                context.removeIf(OrderAssistant::business);
                context.add(question);
                answer=answerProvider.stream(text,context,scope,onToken);
            }
            var reply=new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,answer.content(),Instant.now(),answer.citations());
            ChatSession saved=history.saveAnswer(session,reply,answer.usesHistory()?projection.dependencies():Set.of(),scope);
            if(combined!=null) agent.remember(scope,id,login,reply.id(),combined);
            if(business!=null) orders.remember(scope,id,login,reply.id(),business.id());
            metrics.timer("chat.answer","result","SUCCESS").record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
            var result=history.project(saved,scope).view();
            if(handoffEnabled)result.suggest(answer.suggestion());
            return result;
        } catch (RuntimeException ex) {
            String code=Failure.classify(ex).code();
            metrics.timer("chat.answer","result",code).record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
            boolean interrupted=Thread.interrupted();
            try {
                store.markFailed(messageId, code);
            } catch (RuntimeException persistenceError) {
                diagnostics.record(Diagnostics.Context.request(tenantId,ownerId,id),
                        "CHAT","PERSIST","ERROR","FAILURE_MARK_FAILED",false);
                ex.addSuppressed(persistenceError);
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            throw ex;
        }
    }

    private boolean isGreeting(String text) {
        String normalized=text.toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\s]+", "");
        return GREETINGS.contains(normalized);
    }
    public void delete(UUID id, AccessScope scope) { raw(id,scope); store.delete(id,scope.userId(),scope.tenantId()); }
    public static class SessionNotFoundException extends RuntimeException { public SessionNotFoundException(UUID id) { super("Chat session not found: "+id); } }
}
