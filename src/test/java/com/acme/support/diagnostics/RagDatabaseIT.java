package com.acme.support.diagnostics;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.dao.DataIntegrityViolationException;
import static org.junit.jupiter.api.Assertions.*;

/** Invoked explicitly inside verification/v2.4/observations.mjs with a disposable database. */
class RagDatabaseIT {
    private static RagObservation.Item row(int tokens) {
        var obs = new RagObservation("ranked");
        obs.path("generation");
        obs.attempt(new RagObservation.Attempt(1,"primary","success",4,1L,tokens,0));
        return obs.finish("success");
    }

    @Test void parallelRotationRollbackAndIsolation() throws Exception {
        String url=System.getenv("OBS_TEST_URL");
        assertTrue(url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/verify"));
        var source=new DriverManagerDataSource(url,"verify",System.getenv("OBS_TEST_PASSWORD"));
        var db=new JdbcTemplate(source);
        var repo=new RagObservationRepository(db,new DataSourceTransactionManager(source));
        if ("resume".equals(System.getenv("OBS_TEST_PHASE"))) {
            UUID target=db.queryForObject("select tenant_id from rag_obs_cursor where last_seq=101",UUID.class);
            repo.append(target,row(102));
            assertEquals(102,db.queryForObject("select last_seq from rag_obs_cursor where tenant_id=?",Long.class,target));
            assertEquals(100,repo.recent(target).size());
            assertEquals(102,repo.recent(target).getFirst().attempts().getFirst().inputTokens());
            System.out.println("T7 T9 resume at 102 PASS");
            return;
        }
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();
        try (var pool=Executors.newFixedThreadPool(4)) {
            var futures=IntStream.rangeClosed(1,103).mapToObj(i->pool.submit(
                    ()->repo.append(i==2 || i==80 ? b:a,row(i==2 || i==80 ? 222 : 111)))).toList();
            for (var future:futures) future.get(30,TimeUnit.SECONDS);
        }
        var before=repo.recent(a);
        assertEquals(100,before.size());
        assertEquals(2,repo.recent(b).size());
        assertTrue(before.stream().allMatch(x->x.attempts().size()==1 && x.attempts().getFirst().inputTokens()==111));
        assertTrue(repo.recent(b).stream().allMatch(x->x.attempts().getFirst().inputTokens()==222));
        assertEquals(2,db.queryForObject("select min(seq) from rag_observation where tenant_id=?",Long.class,a));
        assertThrows(DataIntegrityViolationException.class,()->repo.append(a,row(-1)));
        assertEquals(before,repo.recent(a));
        assertEquals(101,db.queryForObject("select last_seq from rag_obs_cursor where tenant_id=?",Long.class,a));
        try (var lock=source.getConnection(); var stmt=lock.prepareStatement(
                "select last_seq from rag_obs_cursor where tenant_id=? for update")) {
            lock.setAutoCommit(false);
            stmt.setObject(1,a);
            stmt.execute();
            var timeout=assertThrows(org.springframework.dao.DataAccessException.class,()->repo.append(a,row(103)));
            assertEquals("55P03",assertInstanceOf(java.sql.SQLException.class,timeout.getMostSpecificCause()).getSQLState());
            lock.rollback();
            assertEquals(before,repo.recent(a));
        }
        System.out.println("T7 T9 lock timeout PASS");
        System.out.println("T7 T9 parallel 101+2, slots 100+2, child constraint rollback PASS");
    }
}
