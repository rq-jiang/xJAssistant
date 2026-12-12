package com.acme.support.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    public AuthController(AuthService authService) { this.authService=authService; }

    @PostMapping("/register") @ResponseStatus(HttpStatus.CREATED)
    public AuthService.AuthResponse register(@Valid @RequestBody Credentials request) {
        return authService.register(request.username(), request.password());
    }
    @PostMapping("/login")
    public AuthService.AuthResponse login(@Valid @RequestBody Credentials request) {
        return authService.login(request.username(), request.password());
    }

    public record Credentials(@NotBlank @Size(min=3,max=80) @Pattern(regexp="[A-Za-z0-9_.@-]+") String username,
                              @NotBlank @Size(min=8,max=128) String password) {}
}
