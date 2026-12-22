package com.acme.support.orders;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.ChatMessage;
import org.springframework.stereotype.Component;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static com.acme.support.orders.OrderClient.*;

@Component
public final class OrderAssistant {
    static final String PREFIX="【模拟订单】";
    private static final String HIDDEN="未找到可查询的订单，请核对订单或账号。";
    private static final Pattern ID=Pattern.compile("(?<![A-Z0-9])(?:ORD-)?([0-9]{4,16})(?![A-Z0-9])");
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZONE);
    private final OrderClient client;
    private final Clock clock;
    private record Key(String owner,UUID session,String login,UUID reply) {}
    private record Previous(String id,Instant expires) {}
    private final Map<Key,Previous> recent=Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<Key,Previous> eldest){return size()>1024;}
    });
    public record Request(String number,boolean week,boolean shipping,boolean write,boolean clarify,String previous,String aftercare) {
        public String label(){return PREFIX+(aftercare!=null?aftercare+"咨询":write?"操作请求":shipping?"查询物流":"查询订单");}
    }
    public record Reply(String text,String id,String suggestion) {}
    @org.springframework.beans.factory.annotation.Autowired
    public OrderAssistant(OrderClient client){this(client,Clock.systemUTC());}
    OrderAssistant(OrderClient client,Clock clock){this.client=client;this.clock=clock;}

    public static boolean business(ChatMessage message){return message.content().startsWith(PREFIX)||message.content().startsWith("【模拟工单】");}
    public Request classify(String text,List<ChatMessage> history,AccessScope scope,UUID session,String login){
        String s=Normalizer.normalize(text,Normalizer.Form.NFKC).toUpperCase(Locale.ROOT).replaceAll("\\s+","");
        var last=history.isEmpty()?null:history.getLast();
        Previous prior=last!=null && last.role()==ChatMessage.Role.ASSISTANT && business(last)
                ?recent.get(new Key(owner(scope),session,login,last.id())):null;
        if(prior!=null && !prior.expires.isAfter(clock.instant())) prior=null;
        boolean write=s.matches(".*(我要|帮我|申请|办理|给我|立即|直接|请|执行)(取消订单|退货|退款|换货|改地址|修改地址).*")
                ||s.matches("(退款|退货|换货|取消订单|修改地址)[！!。]*");
        boolean policy=s.matches(".*(一般|政策|制度|规则|流程|通常|如何申请|怎么申请).*");
        if(s.matches(".*(如何申请|怎么申请|申请流程|退款政策|退货规则).*")&&!s.contains("帮我")) write=false;
        if(!policy && s.matches(".*(能退吗|能换吗|可以退吗|可以换吗|退货|换货|售后申请).*")) write=true;
        String care=null;
        if(!policy && !s.matches(".*(退款|退订|退票|退出|退回登录|不想[退换]|不要[退换]|不[退换]了|取消.*(售后|退货|换货)|换地址|换密码).*")
                && s.matches(".*(申请售后|办理售后|售后申请|退货|换货|退换|退掉|退了|退一下|退这|退那|能退吗|可以退吗|能换吗|可以换吗|(想要?|要|帮我|申请|办理)[退换]|^[退换].+|把.+[退换]|(这件|这笔|这个).+[退换][。！!？?]?$).*")){
            care=s.contains("换")&&!s.contains("退")?"换货":"退货";
            write=true;
        }
        boolean shipping=s.matches(".*(物流|快递|运单|包裹|到哪|轨迹|配送).*");
        boolean topic=shipping||s.matches(".*(订单|发货|签收|那笔|这笔|那单|这单|查单|收货).*");
        boolean explicit=s.contains("ORD-")||s.contains("尾号");
        var match=ID.matcher(s);
        String number=match.find()?match.group(1):null;
        boolean follow=prior!=null && (topic||number!=null||s.contains("上周")||s.matches("那(个|么)?呢[？?]?"));
        boolean personal=explicit || (number!=null && s.matches("[0-9]{4,16}")) || (topic && (number!=null||s.contains("我")||s.contains("查询")||s.contains("上周")));
        boolean lookup=topic&&!policy&&s.matches(".*(查|到哪|了吗|那笔|这笔|那单|这单|物流呢|发货了没).*");
        if(!write && !personal && (!follow||policy) && !lookup) return null;
        boolean week=s.contains("上周");
        boolean clarify=policy || (number!=null&&number.length()==5) || (s.contains("ORD-")&&!s.matches(".*ORD-[0-9]{6,16}(?![A-Z0-9]).*")) || (explicit&&number==null) || (number!=null&&match.find());
        return new Request(number,week,shipping,write,clarify,follow&&!week&&number==null?prior.id:null,care);
    }

    public void remember(AccessScope scope,UUID session,String login,UUID reply,String id){
        if(login==null) return;
        recent.put(new Key(owner(scope),session,login,reply),new Previous(id,clock.instant().plusSeconds(900)));
    }
    private Reply reply(String result,String message,String id,long start){
        org.slf4j.LoggerFactory.getLogger(getClass()).info("ORDER_READ trace={} result={} elapsedMs={}",
                org.slf4j.MDC.get("traceId"),result,(System.nanoTime()-start)/1_000_000);
        return new Reply(PREFIX+message,id,result.equals("unavailable")?"DEPENDENCY":null);
    }
    public Reply answer(Request r,AccessScope scope){
        long start=System.nanoTime(),deadline=start+3_000_000_000L;
        if(r.aftercare!=null){
            if(r.clarify) return reply("clarify","请提供一笔订单的尾号或商品名称。",null,start);
            if(r.number!=null && r.number.length()>4){
                if(!client.enabled()) return reply("disabled","无法核对完整单号，请提供订单尾号。",null,start);
                try{
                    var list=client.orders(scope,deadline);
                    String suffix=r.number.substring(r.number.length()-4);
                    if(list.stream().noneMatch(o->o.id().equals("ORD-"+r.number))
                            ||list.stream().filter(o->o.suffix().equals(suffix)).count()!=1)
                        return reply("hidden",HIDDEN,null,start);
                }catch(Denied ex){return reply("hidden",HIDDEN,null,start);}
                catch(Unavailable ex){return reply("unavailable","暂时无法核对订单，请稍后重试。",null,start);}
            }
            return reply("aftercare","请核对要办理"+r.aftercare+"的订单。选择订单后还需预览并确认，当前未提交申请。",null,start);
        }
        if(r.write) return reply("read_only","当前仅支持只读查询，未执行任何变更。如有模拟售后入口，请在该页面核验并确认。",null,start);
        if(r.clarify) return reply("clarify","请一次查询一笔订单，并将制度问题分开提问。",null,start);
        if(!client.enabled()) return reply("disabled","订单查询尚未开通。",null,start);
        try {
            var orders=client.orders(scope,deadline);
            var monday=LocalDate.now(clock.withZone(ZONE)).with(DayOfWeek.MONDAY).atStartOfDay(ZONE);
            var matches=orders.stream()
                .filter(o->r.number==null || (r.number.length()==4?o.suffix().equals(r.number):o.id().equals("ORD-"+r.number)))
                .filter(o->r.previous==null || o.id().equals(r.previous))
                .filter(o->!r.week || (!o.created().isBefore(monday.minusWeeks(1).toInstant())&&o.created().isBefore(monday.toInstant())))
                .toList();
            if(matches.isEmpty()) return reply("hidden",HIDDEN,null,start);
            if(matches.size()>1) return reply("multiple","请用尾号或完整订单号确认一笔订单。\n"+
                    matches.stream().limit(5).map(o->"尾号 "+o.suffix()+" · "+TIME.format(o.created()).substring(0,10)+" · "+o.status())
                            .collect(Collectors.joining("\n")),null,start);
            var order=matches.getFirst();
            String summary="尾号 "+order.suffix()+" · "+order.status()+" · 更新于 "+TIME.format(order.updated());
            if(r.shipping && (order.status()==Status.已发货 || order.status()==Status.已签收)){
                var parcels=client.shipments(scope,order,deadline);
                if(parcels.isEmpty()) summary+="\n暂时没有物流轨迹。";
                for(var parcel:parcels) summary+="\n包裹 "+parcel.number()+" · "+parcel.node()+" · 更新于 "+TIME.format(parcel.updated());
            }
            return reply("success",summary+"\n查询时间 "+TIME.format(clock.instant())+"（北京时间）",order.id(),start);
        } catch(Denied ex){return reply("hidden",HIDDEN,null,start);}
        catch(Unavailable ex){return reply("unavailable","查询服务暂不可用，请稍后重试。",null,start);}
    }
}
