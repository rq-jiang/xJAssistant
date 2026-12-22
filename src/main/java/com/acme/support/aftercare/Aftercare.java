package com.acme.support.aftercare;

import com.acme.support.handoff.MatterLock;
import com.acme.support.aftercare.SyntheticService.*;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

@Service
final class Aftercare {
    record Actor(String owner,String login,UUID session) {}
    record Draft(UUID id,UUID requestId,String owner,String login,UUID sessionId,UUID line,String suffix,
                 String product,String kind,int quantity,String reason,long revision,long deadline,long expires,
                 String state,long version,String receipt,long serial) {
        Claim claim(){return new Claim(requestId,line,kind,quantity,reason,revision);}
        String trace(){return requestId.toString().substring(0,8);}
        View view(){
            return new View(id,version,suffix,product,kind,quantity,reason,deadline,expires,
                    state.equals("SUBMITTING")?"UNKNOWN":state,trace(),receipt==null?null:"****"+receipt.substring(6));
        }
    }
    record View(UUID id,long version,String suffix,String product,String kind,int quantity,String reason,
                long deadline,long expires,String state,String trace,String receipt){}
    static final class Invalid extends RuntimeException {}
    static final class Unavailable extends RuntimeException {}
    private static final RowMapper<Draft> ROW=new DataClassRowMapper<>(Draft.class);
    private static final String ACTIVE="state in ('SUBMITTING','UNKNOWN','ACCEPTED')";
    private final JdbcTemplate db;
    final SyntheticService remote;
    private final Clock clock=Clock.systemUTC();

    private final MatterLock matters;
    Aftercare(JdbcTemplate db,SyntheticService remote,MatterLock matters){
        this.db=db;this.remote=remote;this.matters=matters;
    }

    List<Item> items(Actor a){
        try{return remote.items(a.owner);}
        catch(RuntimeException e){throw new Unavailable();}
    }

    List<View> history(Actor a){
        return db.query("select * from aftercare where owner=? and session_id=? and state not in ('DRAFT','CANCELLED','INVALID') order by expires desc",
                ROW,a.owner,a.session).stream().map(Draft::view).toList();
    }

    private Draft get(Actor a,UUID id){
        return db.query("select * from aftercare where owner=? and session_id=? and id=?",ROW,a.owner,a.session,id)
                .stream().findFirst().orElseThrow(Invalid::new);
    }

    static boolean eligible(Item i,int quantity,long now){
        return quantity>0 && quantity<=i.available() && i.reason().equals("OK") && now<i.deadline();
    }

    View preview(Actor a,UUID line,String kind,int quantity,String reason){
        if(!remote.writable()||!Set.of("SIZE","QUALITY").contains(reason)) throw new Invalid();
        Item i=items(a).stream().filter(x->x.line().equals(line)&&x.kind().equals(kind))
                .findFirst().orElseThrow(Invalid::new);
        long now=clock.millis();
        if(!eligible(i,quantity,now)) throw new Invalid();
        UUID id=UUID.randomUUID();
        int count=matters.aftercare(a.owner,line,()->db.update("""
                insert into aftercare(id,request_id,owner,login,session_id,line,suffix,product,kind,quantity,
                  reason,revision,deadline,expires,state)
                select ?,?,?,?,?,?,?,?,?,?,?,?,?,?,'DRAFT'
                where not exists(select 1 from aftercare where owner=? and line=? and
                """+ACTIVE+")",id,UUID.randomUUID(),a.owner,a.login,a.session,line,i.suffix(),i.product(),kind,
                quantity,reason,i.revision(),i.deadline(),Math.min(now+300000,i.deadline()),a.owner,line));
        if(count!=1) throw new Invalid();
        return get(a,id).view();
    }

    // Each update commits before the next network call. The partial unique index covers other sessions/instances.
    View action(Actor a,UUID id,long version,String op){
        Draft d=get(a,id);
        if(!d.state.equals("DRAFT")){
            if(op.equals("status")&&Set.of("UNKNOWN","SUBMITTING","ACCEPTED").contains(d.state)) reconcile(d,false);
            return get(a,id).view();
        }
        if(!d.login.equals(a.login)||d.version!=version||op.equals("status")) throw new Invalid();
        String next="CANCELLED";
        if(op.equals("confirm")){
            if(!remote.writable()) throw new Invalid();
            next=d.expires>clock.millis() && items(a).stream().anyMatch(i->i.line().equals(d.line)
                    && i.kind().equals(d.kind)&&i.revision()==d.revision&&i.deadline()==d.deadline
                    && i.suffix().equals(d.suffix)&&i.product().equals(d.product)
                    && eligible(i,d.quantity,clock.millis()))?"SUBMITTING":"INVALID";
        }
        try {
            String target=next;
            java.util.function.Supplier<List<Draft>> claim=()->db.query("""
                    update aftercare set state=case when expires<=extract(epoch from clock_timestamp())*1000
                      then 'INVALID' else ? end,version=version+1
                    where id=? and login=? and state='DRAFT' and version=? returning *
                    """,ROW,target,id,a.login,version);
            var changed=op.equals("confirm")?matters.aftercare(a.owner,d.line,claim):claim.get();
            if(!changed.isEmpty()&&changed.getFirst().state.equals("SUBMITTING")) reconcile(changed.getFirst(),true);
        } catch(DuplicateKeyException conflict){throw new Invalid();}
        return get(a,id).view();
    }

    private void reconcile(Draft d,boolean create){
        long start=System.nanoTime();
        String outcome="unchanged";
        try{
            Result r=remote.result(d.owner,d.claim(),create);
            int changed=db.update("""
                    update aftercare set state=?,serial=?,receipt=?,version=version+1 where id=? and serial<?
                    and (state in ('SUBMITTING','UNKNOWN') or
                      (state='ACCEPTED' and receipt=? and ? in ('APPROVED','DENIED')))
                    """,r.state(),r.serial(),r.receipt(),d.id,r.serial(),r.receipt(),r.state());
            if(changed==1) outcome=r.state();
        }catch(RuntimeException e){
            outcome="unverified-"+e.getClass().getSimpleName();
            db.update("update aftercare set state='UNKNOWN', version=version+1 where id=? and state='SUBMITTING'",d.id);
        }finally{
            LoggerFactory.getLogger(Aftercare.class).info("aft trace={} action={} from={} result={} attempt=1 ms={}",
                    d.trace(),create?"create":"lookup",d.state,outcome,(System.nanoTime()-start)/1000000);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void recover(){
        if(remote.active()) db.query("select * from aftercare where state in ('SUBMITTING','UNKNOWN')",ROW)
                .forEach(d->reconcile(d,false));
    }
}
