package com.tomatolive.auth.api;

import java.util.UUID;

public record AuthResponse(UUID id, String email, String role, String token) {
}
