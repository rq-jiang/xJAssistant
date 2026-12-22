package com.acme.support.aftercare;

import com.acme.support.application.ChatService;
import com.acme.support.aftercare.Aftercare.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/sessions/{session}/aftercare")
public class AftercareController {
    private final ChatService chat;
    private final Aftercare service;
    public AftercareController(ChatService chat,Aftercare service){this.chat=chat;this.service=service;}

    private Actor actor(UUID session,Jwt jwt){
        if(!service.remote.active()||jwt.getId()==null||jwt.getId().isBlank()) throw new Invalid();
        UUID tenant=UUID.fromString(jwt.getClaimAsString("tenant_id")),user=UUID.fromString(jwt.getSubject());
        chat.get(session,chat.snapshot(user,tenant));
        return new Actor(tenant+"/"+user,jwt.getId(),session);
    }

    @GetMapping
    public Object list(@PathVariable UUID session,@AuthenticationPrincipal Jwt jwt){
        if(!service.remote.active()) return Map.of("enabled",false);
        Actor a=actor(session,jwt);
        var records=service.history(a);
        boolean bound=!records.isEmpty();
        if(!bound&&service.remote.writable()) bound=!service.items(a).isEmpty();
        return Map.of("enabled",bound,"write",service.remote.writable(),"records",records);
    }

    @GetMapping("/items")
    public Object items(@PathVariable UUID session,@AuthenticationPrincipal Jwt jwt){
        return service.items(actor(session,jwt));
    }

    @PostMapping("/preview")
    public View preview(@PathVariable UUID session,@AuthenticationPrincipal Jwt jwt,@RequestBody JsonNode body){
        Actor a=actor(session,jwt);
        var n=body.path("quantity");
        if(body.size()!=4||!n.isIntegralNumber()||!n.canConvertToInt()) throw new Invalid();
        return service.preview(a,UUID.fromString(body.path("line").asText()),body.path("kind").asText(),
                n.intValue(),body.path("reason").asText());
    }

    @PostMapping("/{op:confirm|cancel|status}")
    public View action(@PathVariable UUID session,@AuthenticationPrincipal Jwt jwt,
                       @PathVariable String op,@RequestBody JsonNode body){
        Actor a=actor(session,jwt);
        if(body.size()!=2||!body.path("version").isIntegralNumber()||!body.path("version").canConvertToLong())
            throw new Invalid();
        return service.action(a,UUID.fromString(body.path("id").asText()),body.path("version").longValue(),op);
    }

    @ExceptionHandler(com.acme.support.handoff.MatterLock.Protected.class)
    ResponseEntity<?> blocked(){return ResponseEntity.status(409).body(Map.of("message","该商品已有工单保护，请查询工单进度。"));}
    @ExceptionHandler({Invalid.class,IllegalArgumentException.class})
    ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("message","无法办理，请核对商品、数量、已有申请和预览有效期。"));}
    @ExceptionHandler(Unavailable.class)
    ResponseEntity<?> unavailable(){return ResponseEntity.status(503).body(Map.of("message","暂时无法核实售后资格。"));}
}
