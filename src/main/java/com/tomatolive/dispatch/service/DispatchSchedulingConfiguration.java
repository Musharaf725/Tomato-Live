package com.tomatolive.dispatch.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(
		name = "app.dispatch.schedulers-enabled",
		havingValue = "true",
		matchIfMissing = true)
public class DispatchSchedulingConfiguration {
}
