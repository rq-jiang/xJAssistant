package com.acme.support.orders;

import com.acme.support.access.AccessScope;
import com.acme.support.aftercare.ReturnEligibility;
import com.acme.support.aftercare.ReturnEligibility.Item;
import com.acme.support.domain.ChatMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;
import static com.acme.support.orders.OrderClient.*;
import static com.acme.support.orders.AgentPlanner.*;

@Component
@ConditionalOnProperty(name="agent.enabled",havingValue="true")
public final class CustomerAgent {
    private static final String HIDDEN="未找到可核对的订单，请核对商品、订单或账号。";
    private static final String GUIDE="请在“模拟售后”中核对、预览并确认，当前未提交申请。";
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private static final Pattern NUMBER=Pattern.compile("[0-9]+");
    private static final Pattern SHIPPING=Pattern.compile("物流|快递|包裹|运单|到哪里|到哪|轨迹|配送|发货");
    private static final Pattern QUESTION=Pattern.compile("退货资格|(?:能不能|可不可以|能否|是否可以|可以|能|可)(?:申请)?退(?:货)?");
    private static final Pattern LEGACY=Pattern.compile("一般|政策|制度|规则|流程|通常|如何申请|怎么申请|退款|换货|取消订单|改地址|(?:帮我|我要|(?<!申)请|立即|直接|办理|提交)(?:申请)?退|申请售后");
    private record Key(String owner,UUID session,String login,UUID reply) {}
    private record Choices(boolean shipping,String product,List<String> suffixes,Instant expires) {}
    public record Task(boolean shipping,String number,String product,boolean invalid) {}
    public record Result(String text,String suggestion,Choices choices) {}
    private final Map<Key,Choices> recent=Collections.synchronizedMap(new LinkedHashMap<>() {
        protected boolean removeEldestEntry(Map.Entry<Key,Choices> entry){return size()>1024;}
    });
    private final AgentPlanner planner;
    private final OrderClient orders;
    private final ReturnEligibility returns;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    CustomerAgent(AgentPlanner planner,OrderClient orders,ReturnEligibility returns){
        this(planner,orders,returns,Clock.systemUTC());
    }
    CustomerAgent(AgentPlanner planner,OrderClient orders,ReturnEligibility returns,Clock clock){
        if(!orders.enabled()) throw new IllegalArgumentException("Missing synthetic orders");
        this.planner=planner;
        this.orders=orders;
        this.returns=returns;
        this.clock=clock;
    }

    public Task classify(String raw,List<ChatMessage> history,AccessScope scope,UUID session,String login){
        String s=Normalizer.normalize(raw,Normalizer.Form.NFKC).toUpperCase(Locale.ROOT).replaceAll("\\s+","");
        if(login!=null&&!history.isEmpty()&&s.matches("(尾号)?[0-9]{4}")){
            var last=history.getLast();
            var c=recent.get(new Key(owner(scope),session,login,last.id()));
            String suffix=s.substring(s.length()-4);
            if(c!=null&&last.role()==ChatMessage.Role.ASSISTANT&&clock.instant().isBefore(c.expires)
                    &&c.suffixes.contains(suffix)) return new Task(c.shipping,suffix,c.product,false);
        }
        boolean shipping=SHIPPING.matcher(s).find();
        if(LEGACY.matcher(s).find()||!QUESTION.matcher(s).find()||
                !(shipping||s.matches(".*(订单|签收|尾号|ORD-|这单|这笔).*"))) return null;
        var numbers=NUMBER.matcher(s);
        String number=numbers.find()?numbers.group():"";
        boolean invalid=numbers.find()||!number.matches("([0-9]{4}|[0-9]{6,16})?")
                ||s.contains("ORD-")&&(!s.contains("ORD-"+number)||number.length()<6||s.indexOf("ORD-")!=s.lastIndexOf("ORD-"))
                ||s.contains("尾号")&&(number.length()!=4||!s.contains("尾号"+number)||s.indexOf("尾号")!=s.lastIndexOf("尾号"))
                ||s.matches(".*([A-Z][0-9]|[0-9][A-Z]).*");
        // Strip only known query words. Keep unknown subjects to prevent guessing a different item.
        String product=SHIPPING.matcher(QUESTION.matcher(s).replaceAll("")).replaceAll("").replaceAll(
                "ORD-|[0-9]+|[\\p{Punct}，。！？、]|帮我|请问|怎么样|什么情况|查询|查看|查一下|一下|请|查|我的|我|这笔|这单|这个|这件|订单号|订单|尾号|如果|是否|已经|签收|现在|还|吗|呢|了|的|在哪里|哪里|情况|模拟","");
        return new Task(shipping,number,product,invalid);
    }

    public void remember(AccessScope scope,UUID session,String login,UUID reply,Result result){
        if(login!=null&&result.choices!=null) recent.put(new Key(owner(scope),session,login,reply),result.choices);
    }

    private Result reply(String text){
        return new Result(OrderAssistant.PREFIX+text,null,null);
    }
    private static void check(long end){
        if(Thread.currentThread().isInterrupted()) throw new CancellationException();
        if(end-System.nanoTime()<=0) throw new Unavailable();
    }
    public Result execute(Task task,AccessScope scope){
        if(task.invalid) return reply("请提供一个四位尾号或完整订单编号。");
        long start=System.nanoTime();
        var plan=planner.plan(task.shipping,!task.number.isEmpty());
        var actual=new ArrayList<String>();
        String outcome="cancelled";
        long end=System.nanoTime()+3_000_000_000L;
        try {
            var result=read(task,scope,plan,actual,end);
            check(end);
            outcome=result.choices==null?"answered":"clarify";
            return result;
        } catch(Denied e){
            outcome="denied";
            return reply(HIDDEN);
        } catch(Unavailable|IllegalStateException e){
            if(Thread.currentThread().isInterrupted()) throw new CancellationException();
            outcome="unavailable";
            return new Result(OrderAssistant.PREFIX+"查询服务暂不可用，请稍后重试。","DEPENDENCY",null);
        } finally {
            org.slf4j.LoggerFactory.getLogger(getClass()).info(
                    "AGENT_READ source={} planned={} actual={} outcome={} elapsedMs={}",
                    plan.source(),plan.steps(),actual,outcome,(System.nanoTime()-start)/1_000_000);
        }
    }

    private Result read(Task task,AccessScope scope,Plan plan,List<String> actual,long end){
        check(end);
        actual.add(ORDERS);
        var all=orders.orders(scope,end);
        check(end);
        var candidates=all.stream().filter(o->task.number.isEmpty()||o.suffix().equals(task.number)
                ||o.id().equals("ORD-"+task.number)).toList();
        if(candidates.isEmpty()) return reply(HIDDEN);
        if(!task.number.isEmpty()&&(candidates.size()!=1||!unique(all,candidates.getFirst())))
            return reply("订单尾号重复，请在模拟售后页面核对。");

        List<Parcel> parcels=List.of();
        List<Item> items=List.of();
        for(String step:plan.steps().subList(1,plan.steps().size())){
            check(end);
            if(ITEMS.equals(step)){
                actual.add(ITEMS);
                var catalog=returns.read(scope,end);
                check(end);
                var matches=catalog.stream().filter(i->task.product.isEmpty()
                        ||task.product.equals(i.product().replaceFirst("^模拟",""))).toList();
                if(!task.product.isEmpty()){
                    candidates=candidates.stream().filter(o->matches.stream()
                            .anyMatch(i->i.suffix().equals(o.suffix()))).toList();
                }
                if(candidates.isEmpty()) return reply(HIDDEN);
                if(candidates.stream().anyMatch(o->!unique(all,o)))
                    return reply("订单尾号重复，请在模拟售后页面核对。");
                if(candidates.size()>1){
                    var options=candidates.stream().map(Order::suffix).limit(5).toList();
                    return new Result(OrderAssistant.PREFIX+"有多笔匹配，请回复一个订单尾号（最多展示五笔）："
                            +String.join("、",options),null,
                            new Choices(task.shipping,task.product,options,clock.instant().plusSeconds(900)));
                }
                String suffix=candidates.getFirst().suffix();
                items=matches.stream().filter(i->suffix.equals(i.suffix())).toList();
                if(items.size()>1) return reply("有多件商品匹配，请在模拟售后页面核对具体商品。");
            } else if(TRACK.equals(step)){
                if(candidates.size()!=1) throw new Denied();
                Order o=candidates.getFirst();
                if(o.status()==Status.已发货||o.status()==Status.已签收){
                    actual.add(TRACK);
                    parcels=orders.shipments(scope,o,end);
                    check(end);
                }
            } else throw new Denied();
        }
        return render(candidates.getFirst(),items,task.shipping,parcels);
    }
    private static boolean unique(List<Order> all,Order order){
        return all.stream().filter(o->o.suffix().equals(order.suffix())).count()==1;
    }
    private Result render(Order order,List<Item> items,boolean shipping,List<Parcel> parcels){
        Instant now=clock.instant();
        StringBuilder text=new StringBuilder("查询时间（北京）").append(TIME.format(now))
                .append("，订单尾号").append(order.suffix()).append("，").append(order.status()).append("。");
        if(shipping&&parcels.isEmpty()) text.append("暂无物流节点。");
        for(var p:parcels) text.append("包裹").append(p.number()).append("：").append(p.node())
                .append("（").append(TIME.format(p.updated())).append("）。");
        if(order.status()!=Status.已签收) text.append("当前未签收，暂不可申请退货。");
        else if(items.isEmpty()) text.append("暂无可核对的退货资料。");
        else {
            Item item=items.getFirst();
            text.append(item.product());
            if("OK".equals(item.reason())&&item.available()>0&&now.toEpochMilli()<item.deadline())
                text.append("可申请退货 ").append(item.available()).append(" 件，截止 ")
                        .append(TIME.format(Instant.ofEpochMilli(item.deadline()))).append("。");
            else text.append("暂不可申请退货。");
        }
        return reply(text.append(GUIDE).toString());
    }
}
