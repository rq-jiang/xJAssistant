package com.acme.support.handoff;

import com.acme.support.handoff.TicketClient.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;

@Service
final class HandoffService {
    record Actor(String owner,UUID session,String login,long revision){}
    record Link(UUID line,long version,UUID requestId){}
    record Row(UUID id,UUID scopeId,String owner,UUID sessionId,String login,long revision,Category category,
               int template,UUID aftercareId,Long aftVersion,UUID sharedRef,UUID requestId,long expires,
               Long consentedAt,Long checkedAt,Long terminalAt,String state,long version,long remoteVersion,String ticketRef){
        Payload payload(){return new Payload(requestId,category,template,category.summary,sharedRef);}
        String key(){return sessionId+"/"+category;}
        View view(boolean stale){
            return new View(id,sessionId,version,category,category.summary,aftercareId,
                    sharedRef==null?null:shortId(sharedRef),expires,state.equals("SENDING")?"UNKNOWN":state,
                    consentedAt==null?null:shortId(requestId),ticketRef==null?null:"****"+ticketRef.substring(6),
                    checkedAt,stale,consentedAt!=null&&Set.of("SENDING","UNKNOWN").contains(state)
                    &&System.currentTimeMillis()-consentedAt>=86400000L);
        }
    }
    record View(UUID id,UUID sessionId,long version,Category category,String summary,UUID aftercareId,
                String sharedTrace,long expires,String state,String trace,String ticket,Long checkedAt,
                boolean stale,boolean manual){}
    record Claim(Row row,boolean send){}
    static class Missing extends RuntimeException {}
    static class Conflict extends RuntimeException {}
    static class Disabled extends RuntimeException {}
    private static final String NOW="floor(extract(epoch from clock_timestamp())*1000)::bigint";
    private static final RowMapper<Row> MAPPER=new DataClassRowMapper<>(Row.class);
    private final JdbcTemplate db;
    private final MatterLock lock;
    final TicketClient client;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;
    private final ConcurrentMap<UUID,CompletableFuture<View>> reads=new ConcurrentHashMap<>();

    HandoffService(JdbcTemplate db,MatterLock lock,TicketClient client,TransactionTemplate tx,MeterRegistry metrics){
        this.db=db;this.lock=lock;this.client=client;this.tx=tx;this.metrics=metrics;
        if(client.active()){
            for(String state:List.of("SENDING","UNKNOWN","ACCEPTED","TAKEN")){
                io.micrometer.core.instrument.Gauge.builder("handoff.active",this,
                        service->service.db.queryForObject("select count(*) from handoff_request where state=?",Long.class,state))
                        .tag("state",state).register(metrics);
            }
            io.micrometer.core.instrument.Gauge.builder("handoff.oldest.unknown.seconds",this,
                    service->service.db.queryForObject("select coalesce(("+NOW+"-min(consented_at))/1000,0) "+
                            "from handoff_request where state in ('SENDING','UNKNOWN')",Long.class)).register(metrics);
        }
    }

    private static String shortId(UUID id){return id.toString().substring(0,8);}
    private Row find(Actor a,UUID id,boolean update){
        return db.query("select * from handoff_request where id=? and owner=? and session_id=?"+(update?" for update":""),
                MAPPER,id,a.owner,a.session).stream().findFirst().orElseThrow(Missing::new);
    }
    private Link link(Actor a,UUID id,boolean update){
        if(id==null)return null;
        return db.query("""
                select line,version,request_id from aftercare where owner=? and session_id=? and id=?
                and state not in ('DRAFT','INVALID','CANCELLED')
                """+(update?" for update":""),new DataClassRowMapper<>(Link.class),a.owner,a.session,id)
                .stream().findFirst().orElseThrow(Missing::new);
    }
    private Optional<Row> active(UUID scope){
        return db.query("select * from handoff_request where scope_id=? and "+MatterLock.ACTIVE,MAPPER,scope)
                .stream().findFirst();
    }
    List<View> list(Actor a){
        return db.query("select * from handoff_request where owner=? and session_id=? and consented_at is not null order by consented_at desc",
                MAPPER,a.owner,a.session).stream().map(r->r.view(false)).toList();
    }

    View preview(Actor a,Category category,UUID aft,boolean share){
        if(!client.writable())throw new Disabled();
        if((category==Category.AFTERCARE)!=(aft!=null)||share&&aft==null)throw new IllegalArgumentException();
        Link orig=link(a,aft,false);
        String key=orig==null?a.session+"/"+category:"line/"+orig.line;
        return lock.locked(a.owner,key,scope->{
            var current=link(a,aft,true);
            var existing=active(scope);
            if(existing.isPresent())return existing.get().view(false);
            UUID id=UUID.randomUUID();
            db.update("""
                    insert into handoff_request(id,scope_id,owner,session_id,login,revision,category,
                       aftercare_id,aft_version,shared_ref,request_id,expires)
                    values(?,?,?,?,?,?,?,?,?,?,?,
                    """+NOW+"+300000)",id,scope,a.owner,a.session,a.login,a.revision,category.name(),
                    aft,current==null?null:current.version,share?current.requestId:null,UUID.randomUUID());
            return find(a,id,false).view(false);
        });
    }

    private void audit(Row row,String action,String state,long elapsed,String error){
        db.update("insert into handoff_event(handoff_id,action,old_state,new_state,elapsed_ms,error_code) values(?,?,?,?,?,?)",
                row.id,action,row.state,state,elapsed,error);
    }

    View decide(Actor a,UUID id,long version,boolean confirm){
        Row draft=find(a,id,false);
        if(draft.consentedAt!=null)return draft.view(false);
        if(confirm&&!client.writable())throw new Disabled();
        Link orig=link(a,draft.aftercareId,false);
        Claim claim=lock.locked(a.owner,orig==null?draft.key():"line/"+orig.line,scope->{
            Link current=link(a,draft.aftercareId,true);
            Row row=find(a,id,true);
            if(row.consentedAt!=null)return new Claim(row,false);
            if(!row.state.equals("DRAFT")||!a.login.equals(row.login)||version!=row.version)throw new Conflict();
            // Recheck access after waiting for the matter lock. The snapshot at request entry
            // must still match the preview and the current authorization revision.
            long revision=db.queryForObject("""
                    select coalesce((select revision from access_revision where tenant_id=s.tenant_id),1)
                    from chat_session s join app_user u on u.id=s.owner_user_id and u.tenant_id=s.tenant_id
                    where s.id=? and u.enabled and s.tenant_id::text||'/'||u.id::text=?
                    for share of s,u
                    """,Long.class,a.session,a.owner);
            boolean valid=revision==a.revision&&scope.equals(row.scopeId)&&row.template==1&&a.revision==row.revision
                    &&(current==null||current.version==row.aftVersion&&
                    (row.sharedRef==null||current.requestId.equals(row.sharedRef)));
            var existing=active(scope);
            String next=!confirm?"CANCELLED":!valid||existing.isPresent()?"INVALID":"SENDING";
            int changed=db.update("update handoff_request set login=null,state=?,version=version+1,"+
                    "consented_at=case when ?='SENDING' then "+NOW+" end "+
                    "where id=? and state='DRAFT' and version=? and expires>"+NOW,next,next,id,version);
            if(changed!=1)throw new Conflict();
            audit(row,confirm?"CONFIRM":"CANCEL",next,0,"");
            if(confirm&&valid&&existing.isPresent())return new Claim(existing.get(),false);
            return new Claim(find(a,id,false),next.equals("SENDING"));
        });
        if(claim.row.state.equals("INVALID"))throw new Conflict();
        return claim.send?exchange(claim.row,true):claim.row.view(false);
    }

    View status(Actor a,UUID id){
        Row row=find(a,id,false);
        if(row.consentedAt==null)throw new Missing();
        if(row.terminalAt!=null)return row.view(false);
        return lookup(row);
    }
    private View lookup(Row row){
        var one=new CompletableFuture<View>();
        var running=reads.putIfAbsent(row.id,one);
        if(running!=null)return running.join();
        try{
            var view=exchange(row,false);
            one.complete(view);
            return view;
        }catch(RuntimeException e){one.completeExceptionally(e);throw e;}
        finally{reads.remove(row.id,one);}
    }

    static boolean advance(String from,String to){
        return switch(from){
            case "SENDING","UNKNOWN" -> Set.of("ACCEPTED","REJECTED","TAKEN","RESOLVED").contains(to);
            case "ACCEPTED" -> Set.of("TAKEN","RESOLVED").contains(to);
            case "TAKEN" -> to.equals("RESOLVED");
            default -> false;
        };
    }

    // Network I/O always occurs after the transaction awarding the only send right.
    private View exchange(Row row,boolean create){
        String action=create?"create":"lookup";
        metrics.counter("handoff."+action+"_attempt").increment();
        long start=System.nanoTime();
        try{
            Receipt result=client.exchange(row.owner,row.payload(),create);
            return persist(row,action,start,result,"");
        }catch(RuntimeException error){
            metrics.counter("handoff.unverified","reason",error.getClass().getSimpleName()).increment();
            try{return persist(row,action,start,null,error.getClass().getSimpleName());}
            catch(RuntimeException unavailable){return row.view(true);}
        }
    }

    private View persist(Row row,String action,long start,Receipt receipt,String failure){
        return tx.execute(status->{
            db.queryForObject("select id from handoff_scope where id=? for update",UUID.class,row.scopeId);
            Row old=db.queryForObject("select * from handoff_request where id=? for update",MAPPER,row.id);
            if(old.terminalAt!=null)return old.view(false);
            String next=old.state;
            String error=failure;
            boolean valid=receipt!=null && (old.ticketRef==null||old.ticketRef.equals(receipt.ticketRef()))
                    && (receipt.remoteVersion()>old.remoteVersion&&advance(old.state,receipt.state())
                    ||receipt.remoteVersion()==old.remoteVersion&&old.state.equals(receipt.state()));
            if(valid){
                next=receipt.state();
                boolean terminal=next.equals("RESOLVED")||next.equals("REJECTED");
                db.update("update handoff_request set state=?,remote_version=?,ticket_ref=?,version=version+1,"+
                        "checked_at="+NOW+",terminal_at=case when ? then "+NOW+" end where id=?",
                        next,receipt.remoteVersion(),receipt.ticketRef(),terminal,row.id);
            }else{
                if(receipt!=null){
                    error="STATE_CONFLICT";
                    metrics.counter("handoff.unverified","reason",error).increment();
                }
                if(old.state.equals("SENDING")){
                    next="UNKNOWN";
                    db.update("update handoff_request set state='UNKNOWN',version=version+1 where id=?",row.id);
                }
            }
            long ms=(System.nanoTime()-start)/1000000;
            audit(old,action,next,ms,error);
            LoggerFactory.getLogger(HandoffService.class).info("hof trace={} action={} from={} to={} ms={} error={}",
                    shortId(old.requestId),action,old.state,next,ms,error);
            return db.queryForObject("select * from handoff_request where id=?",MAPPER,row.id).view(!valid);
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover(){
        if(!client.active())return;
        Thread.startVirtualThread(()->{
            UUID cursor=null;
            while(!Thread.currentThread().isInterrupted()){
                var batch=db.query("select * from handoff_request where "+MatterLock.ACTIVE+
                        " and (?::uuid is null or id>?) order by id limit 20",MAPPER,cursor,cursor);
                if(batch.isEmpty())return;
                for(Row row:batch){cursor=row.id;lookup(row);}
            }
        });
    }

    @Scheduled(fixedDelayString="${hof.cleanup-interval:PT1H}",initialDelayString="${hof.cleanup-initial:PT1M}")
    public void cleanup(){
        db.update("delete from handoff_request where consented_at is null and (state!='DRAFT' or expires<="+NOW+")");
        // Delete scope identifiers left by discarded previews, never active protection.
        db.update("""
                delete from handoff_scope s where s.id in
                  (select h.id from handoff_scope h where not exists
                    (select 1 from handoff_request r where r.scope_id=h.id) for update skip locked)
                """);
        if(!client.active())return;
        for(Row row:db.query("select * from handoff_request where terminal_at<="+NOW+"-604800000",MAPPER)){
            try{
                client.purge(row.owner,row.requestId);
                db.update("delete from handoff_request where id=? and terminal_at=?",row.id,row.terminalAt);
            }catch(RuntimeException e){metrics.counter("handoff.cleanup_failed").increment();}
        }
    }
}
