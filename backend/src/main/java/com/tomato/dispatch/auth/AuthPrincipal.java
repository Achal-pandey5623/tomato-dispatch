package com.tomato.dispatch.auth;

public record AuthPrincipal(
        String userId,
        String actorId,
        String email,
        Role role
) {
    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
