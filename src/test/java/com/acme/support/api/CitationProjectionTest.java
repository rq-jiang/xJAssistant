package com.acme.support.api;

import com.acme.support.domain.AnswerCitation;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CitationProjectionTest {
    private AnswerCitation source(int i) {
        return new AnswerCitation(UUID.randomUUID(),"制度","第"+i+"节",i,"摘录",1);
    }

    @Test void preservesOriginalNumbersWithoutChangingDependencies() {
        var all=List.of(source(1),source(2),source(3));
        var view=CitationProjection.from("甲 [3] 乙 [1] 丙 [3]",all);
        assertEquals(List.of(1,3),view.items().stream().map(AnswerCitation::sourceNumber).toList());
        assertEquals("LEGACY",view.items().getLast().locationStatus());
        assertFalse(view.invalid());
        assertEquals(3,all.size());
        assertNull(all.getLast().sourceNumber());
    }

    @Test void rejectsBrokenReferencesAndDoesNotInventSources() {
        var all=List.of(source(1));
        assertTrue(CitationProjection.from("无编号",all).items().isEmpty());
        for (String text:List.of("[0]","[-1]","[2]","[01]","[1234567890123456789]")) {
            var view=CitationProjection.from(text,all);
            assertTrue(view.invalid());
            assertTrue(view.items().isEmpty());
        }
    }
}
