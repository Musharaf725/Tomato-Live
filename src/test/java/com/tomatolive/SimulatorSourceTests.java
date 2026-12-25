package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class SimulatorSourceTests {

	@Test
	void simulatorSourceRunsWithoutExternalDependencies() throws IOException, InterruptedException {
		Process process = new ProcessBuilder("java", "scripts/Simulator.java", "--help")
				.directory(Path.of("").toAbsolutePath().toFile())
				.redirectErrorStream(true)
				.start();
		String output = runAndRead(process);
		assertEquals(0, process.exitValue(), output);
		assertTrue(output.contains("BASE_URL"));
		assertTrue(output.contains("DURATION_SECONDS"));
		assertTrue(output.contains("DRAIN_SECONDS"));
	}

	@Test
	void simulatorAcceptsLocalDryRunConfigWithoutCallingTheService() throws IOException, InterruptedException {
		Process process = new ProcessBuilder("java", "scripts/Simulator.java", "--check-config",
				"--WEBHOOK_SECRET=non-production-test-value",
				"--BASE_URL=http://localhost:8080", "--RIDERS=1", "--ORDERS=0", "--DURATION_SECONDS=1")
				.directory(Path.of("").toAbsolutePath().toFile())
				.redirectErrorStream(true)
				.start();

		String output = runAndRead(process);

		assertEquals(0, process.exitValue(), output);
		assertTrue(output.contains("Configuration valid"));
	}

	@Test
	void simulatorAcceptsConfigurableDrainDuringLocalDryRun() throws IOException, InterruptedException {
		Process process = new ProcessBuilder("java", "scripts/Simulator.java", "--check-config",
				"--WEBHOOK_SECRET=non-production-test-value",
				"--BASE_URL=http://localhost:8080", "--RIDERS=1", "--ORDERS=0",
				"--DURATION_SECONDS=1", "--DRAIN_SECONDS=90")
				.directory(Path.of("").toAbsolutePath().toFile())
				.redirectErrorStream(true)
				.start();

		String output = runAndRead(process);

		assertEquals(0, process.exitValue(), output);
		assertTrue(output.contains("Configuration valid"));
	}

	@Test
	void simulatorRejectsOutOfRangeDrainDuration() throws IOException, InterruptedException {
		Process process = new ProcessBuilder("java", "scripts/Simulator.java", "--check-config",
				"--WEBHOOK_SECRET=non-production-test-value",
				"--BASE_URL=http://localhost:8080", "--RIDERS=1", "--ORDERS=0",
				"--DURATION_SECONDS=1", "--DRAIN_SECONDS=3601")
				.directory(Path.of("").toAbsolutePath().toFile())
				.redirectErrorStream(true)
				.start();

		String output = runAndRead(process);

		assertEquals(1, process.exitValue(), output);
		assertTrue(output.contains("DRAIN_SECONDS 0..3600"));
	}

	@Test
	void simulatorRejectsNonLoopbackTargets() throws IOException, InterruptedException {
		Process process = new ProcessBuilder("java", "scripts/Simulator.java", "--check-config",
				"--WEBHOOK_SECRET=non-production-test-value",
				"--BASE_URL=https://example.com", "--RIDERS=1", "--ORDERS=0", "--DURATION_SECONDS=1")
				.directory(Path.of("").toAbsolutePath().toFile())
				.redirectErrorStream(true)
				.start();

		String output = runAndRead(process);

		assertEquals(1, process.exitValue(), output);
		assertTrue(output.contains("BASE_URL must use HTTP(S), target localhost or a loopback IP"));
	}

	private String runAndRead(Process process) throws IOException, InterruptedException {
		boolean completed = process.waitFor(30, TimeUnit.SECONDS);
		if (!completed) {
			process.destroyForcibly();
			throw new AssertionError("Simulator source launch timed out");
		}
		return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}
}
