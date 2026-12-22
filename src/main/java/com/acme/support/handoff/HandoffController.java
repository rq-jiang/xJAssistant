package com.acme.support.handoff;

import com.acme.support.application.ChatService;
import com.acme.support.handoff.HandoffService.*;
import com.acme.support.handoff.TicketClient.Category;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/sessions/{session}/handoffs")
public class HandoffController {
    private final ChatService chat;
    private final HandoffService service;

    public HandoffController(ChatService chat,HandoffService service){this.chat=chat;this.service=service;}

    private Actor actor(UUID session,Jwt jwt){
        if(jwt.getId()==null||jwt.getId().isBlank())throw new Missing();
        UUID user=UUID.fromString(jwt.getSubject()),tenant=UUID.fromString(jwt.getClaimAsString("tenant_id"));
        var scope=chat.snapshot(user,tenant);
        chat.get(session,scope);
        return new Actor(tenant+"/"+user,session,jwt.getId(),scope.revision());
    }

    @GetMapping
    public Object list(@PathVariable UUID session,@AuthenticationPrincipal Jwt jwt){
        var records=service.list(actor(session,jwt));
        return Map.of("enabled",service.client.active()||!records.isEmpty(),"write",service.client.writable(),"records",records);
    }

    @PostMapping("/{op:preview|confirm|cancel|status}")
    public ResponseEntity<View> action(@PathVariable UUID session,@PathVariable String op,
                                        @AuthenticationPrincipal Jwt jwt,@RequestBody JsonNode data){
        Actor a=actor(session,jwt);
        View view;
        if(op.equals("preview")){
            boolean linked=data.has("aftercareId");
            if(!data.path("shareRef").isBoolean()||data.size()!=(linked?3:2))throw new IllegalArgumentException();
            view=service.preview(a,Category.valueOf(data.path("category").asText()),
                    linked?UUID.fromString(data.path("aftercareId").asText()):null,data.path("shareRef").asBoolean());
        }else if(op.equals("status")){
            if(data.size()!=1)throw new IllegalArgumentException();
            view=service.status(a,UUID.fromString(data.path("id").asText()));
        }else{
            var v=data.path("version");
            if(data.size()!=2||!v.isIntegralNumber()||!v.canConvertToLong())throw new IllegalArgumentException();
            view=service.decide(a,UUID.fromString(data.path("previewId").asText()),v.longValue(),op.equals("confirm"));
        }
        return ResponseEntity.status(view.state().equals("UNKNOWN")?202:200).body(view);
    }

    @ExceptionHandler({Missing.class,Conflict.class,Disabled.class,IllegalArgumentException.class})
    ResponseEntity<?> failure(RuntimeException e){
        int status=e instanceof Missing?404:e instanceof Conflict?409:e instanceof Disabled?503:400;
        String message=switch(status){
            case 404 -> "对象不可用。";
            case 409 -> "预览已变更或失效，请重新核对。";
            case 503 -> "模拟工单创建未开通。";
            default -> "请检查交接选项。";
        };
        return ResponseEntity.status(status).body(Map.of("message",message));
    }
}
