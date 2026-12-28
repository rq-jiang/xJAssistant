package com.acme.support.aftercare;

import com.acme.support.access.AccessScope;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.List;

@Component
@ConditionalOnProperty(name="agent.enabled",havingValue="true")
public final class ReturnEligibility {
    public record Item(String suffix,String product,int available,long deadline,String reason) {}
    private final SyntheticService service;

    ReturnEligibility(SyntheticService service){
        if(!service.active()) throw new IllegalArgumentException("Missing synthetic aftercare");
        this.service=service;
    }

    public List<Item> read(AccessScope scope,long end){
        return service.items(scope.tenantId()+"/"+scope.userId(),end).stream()
                .filter(i->"RETURN".equals(i.kind()))
                .map(i->new Item(i.suffix(),i.product(),i.available(),i.deadline(),i.reason())).toList();
    }
}
