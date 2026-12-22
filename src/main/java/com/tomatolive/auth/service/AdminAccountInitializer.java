package com.tomatolive.auth.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class AdminAccountInitializer implements ApplicationRunner {

	private final AuthService authService;
	private final String email;
	private final String password;

	public AdminAccountInitializer(
			AuthService authService,
			@Value("${app.admin.email:}") String email,
			@Value("${app.admin.password:}") String password) {
		this.authService = authService;
		this.email = email;
		this.password = password;
	}

	@Override
	public void run(ApplicationArguments args) {
		authService.ensureAdmin(email, password);
	}
}
