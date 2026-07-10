package com.pbscape;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PBScapeSubmissionClientTest
{
	private MockWebServer server;
	private PBScapeSubmissionClient client;
	private BossMapping.Boss zulrah;

	@Before
	public void setUp() throws IOException
	{
		server = new MockWebServer();
		server.start();
		client = new PBScapeSubmissionClient(new OkHttpClient(), new Gson(), server.url("/api/pb-submissions").toString());
		zulrah = BossMapping.fromPersonalBestKey("Zulrah");
	}

	@After
	public void tearDown() throws IOException
	{
		if (server != null)
		{
			server.shutdown();
		}
	}

	@Test
	public void rejectsMissingAndMalformedKeysWithoutRequest()
	{
		ResultCollector collector = new ResultCollector();
		assertEquals(PBScapeSubmissionClient.SubmitStatus.MISSING_KEY,
			client.submit("  ", "Per Slegt", zulrah, 65_230, collector));
		assertEquals(PBScapeSubmissionClient.SubmitStatus.MALFORMED_KEY,
			client.submit("not-a-key", "Per Slegt", zulrah, 65_230, collector));
		assertEquals(0, server.getRequestCount());
	}

	@Test
	public void sendsAuthenticatedJsonContractWithCurrentRsnBossAndMilliseconds() throws Exception
	{
		server.enqueue(success("FIRST_PERSONAL_BEST", 65_230));
		assertEquals(PBScapeSubmissionClient.SubmitStatus.SUBMITTED,
			client.submit("  pb_live_secret-value  ", "Per Slegt", zulrah, 65_230, new ResultCollector()));

		RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
		assertEquals("POST", request.getMethod());
		assertEquals("Bearer pb_live_secret-value", request.getHeader("Authorization"));
		assertEquals(PBScapeApiConfig.USER_AGENT, request.getHeader("User-Agent"));
		assertTrue(request.getHeader("Content-Type").startsWith("application/json"));
		JsonObject json = new JsonParser().parse(request.getBody().readUtf8()).getAsJsonObject();
		assertEquals("Per Slegt", json.get("rsn").getAsString());
		assertEquals("zulrah", json.get("bossSlug").getAsString());
		assertEquals(65_230, json.get("durationMs").getAsLong());
		assertFalse(json.toString().contains("pb_live_secret-value"));
	}

	@Test
	public void parsesFirstNewAndNotFasterResponses() throws Exception
	{
		assertResult("FIRST_PERSONAL_BEST", 1, 65_230);
		assertResult("NEW_PERSONAL_BEST", 2, 64_000);
		assertResult("NOT_FASTER", 3, 66_000);
	}

	@Test
	public void deliversExpectedErrorStatusesWithoutRetrying() throws Exception
	{
		int[] statuses = {401, 403, 404, 422, 429, 500};
		for (int i = 0; i < statuses.length; i++)
		{
			server.enqueue(new MockResponse().setResponseCode(statuses[i])
				.setBody("{\"success\":false,\"error\":\"TEST\"}"));
			ResultCollector collector = new ResultCollector();
			client.submit("pb_live_test", "Per Slegt", zulrah, 70_000 + i, collector);
			assertEquals(statuses[i], collector.take().statusCode);
		}
		assertEquals(statuses.length, server.getRequestCount());
	}

	@Test
	public void suppressesImmediateDuplicateButAllowsDifferentEncounterData() throws Exception
	{
		server.enqueue(success("NOT_FASTER", 65_230));
		server.enqueue(success("NOT_FASTER", 65_231));
		ResultCollector collector = new ResultCollector();
		assertEquals(PBScapeSubmissionClient.SubmitStatus.SUBMITTED,
			client.submit("pb_live_test", "Per Slegt", zulrah, 65_230, collector));
		assertEquals(PBScapeSubmissionClient.SubmitStatus.DUPLICATE,
			client.submit("pb_live_test", "Per Slegt", zulrah, 65_230, collector));
		assertEquals(PBScapeSubmissionClient.SubmitStatus.SUBMITTED,
			client.submit("pb_live_test", "Per Slegt", zulrah, 65_231, collector));
		collector.take();
		collector.take();
		assertEquals(2, server.getRequestCount());
	}

	@Test
	public void networkFailureIsReportedWithoutThrowing() throws Exception
	{
		String url = server.url("/api/pb-submissions").toString();
		server.shutdown();
		server = null;
		client = new PBScapeSubmissionClient(new OkHttpClient(), new Gson(), url);
		ResultCollector collector = new ResultCollector();
		client.submit("pb_live_test", "Per Slegt", zulrah, 65_230, collector);
		assertTrue(collector.take().networkFailure);
	}

	@Test
	public void mapsOnlyBossesEnabledForUpload()
	{
		assertEquals("alchemical_hydra", BossMapping.fromPersonalBestKey("Alchemical Hydra").slug);
		assertNull(BossMapping.fromPersonalBestKey("Hydra"));
		assertEquals("phosanis_nightmare", BossMapping.fromPersonalBestKey("Phosani's Nightmare").slug);
		assertEquals("phosanis_nightmare", BossMapping.fromPersonalBestKey("Phosani’s Nightmare").slug);
		assertEquals("yama", BossMapping.fromPersonalBestKey("Yama").slug);
		assertEquals("zulrah", BossMapping.fromPersonalBestKey("<col=fff>Zulrah</col>").slug);
		assertNull(BossMapping.fromPersonalBestKey("Vorkath"));
		assertNull(BossMapping.fromPersonalBestKey("Unknown Encounter"));
		assertNull(BossMapping.fromPersonalBestKey("  "));
	}

	@Test
	public void formatsResponsesAndDurationsWithoutTreatingNotFasterAsError()
	{
		PBScapeSubmissionClient.ApiResponse response = new PBScapeSubmissionClient.ApiResponse();
		response.success = true;
		response.durationMs = 65_230;
		response.result = "FIRST_PERSONAL_BEST";
		assertEquals("First Zulrah PB uploaded: 1:05.23", PBScapePlugin.responseMessage(200, response, zulrah));
		response.result = "NEW_PERSONAL_BEST";
		assertEquals("New Zulrah PB uploaded: 1:05.23", PBScapePlugin.responseMessage(200, response, zulrah));
		response.result = "NOT_FASTER";
		assertNull(PBScapePlugin.responseMessage(200, response, zulrah));
		assertEquals("542 ms", PBScapePlugin.formatDuration(542));
		assertEquals("1:02:15.45", PBScapePlugin.formatDuration(3_735_450));
		assertEquals("51.6", PBScapePlugin.formatDuration(51_600));
		assertEquals("51.605", PBScapePlugin.formatDuration(51_605));
		assertEquals("51", PBScapePlugin.formatDuration(51_000));
	}

	@Test
	public void mapsUserFacingErrorMessages()
	{
		assertEquals("Zulrah: Your API key is invalid or revoked. Create a new key on the PBScape website.",
			PBScapePlugin.responseMessage(401, null, zulrah));
		assertEquals("Zulrah: This RuneScape account is not linked to your PBScape account.",
			PBScapePlugin.responseMessage(403, null, zulrah));
		assertEquals("Zulrah: This boss is not supported.", PBScapePlugin.responseMessage(404, null, zulrah));
		assertEquals("Zulrah: Uploads for this boss are currently disabled.",
			PBScapePlugin.responseMessage(422, null, zulrah));
		assertEquals("Zulrah: Too many requests. The upload will be skipped for now.",
			PBScapePlugin.responseMessage(429, null, zulrah));
		assertEquals("Zulrah: The server could not process this PB.",
			PBScapePlugin.responseMessage(503, null, zulrah));
	}

	private void assertResult(String result, int offset, long durationMs) throws Exception
	{
		server.enqueue(success(result, durationMs));
		ResultCollector collector = new ResultCollector();
		client.submit("pb_live_test", "Per Slegt", zulrah, durationMs + offset, collector);
		Result event = collector.take();
		assertEquals(200, event.statusCode);
		assertEquals(result, event.response.result);
	}

	private static MockResponse success(String result, long durationMs)
	{
		return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
			.setBody("{\"success\":true,\"result\":\"" + result + "\",\"durationMs\":" + durationMs + "}");
	}

	private static final class ResultCollector implements PBScapeSubmissionClient.ResultHandler
	{
		private final ArrayBlockingQueue<Result> results = new ArrayBlockingQueue<>(10);

		@Override
		public void onResponse(int statusCode, PBScapeSubmissionClient.ApiResponse response)
		{
			results.add(new Result(statusCode, response, false));
		}

		@Override
		public void onNetworkFailure()
		{
			results.add(new Result(0, null, true));
		}

		private Result take() throws InterruptedException
		{
			Result result = results.poll(2, TimeUnit.SECONDS);
			if (result == null)
			{
				throw new AssertionError("Timed out waiting for HTTP callback");
			}
			return result;
		}
	}

	private static final class Result
	{
		private final int statusCode;
		private final PBScapeSubmissionClient.ApiResponse response;
		private final boolean networkFailure;

		private Result(int statusCode, PBScapeSubmissionClient.ApiResponse response, boolean networkFailure)
		{
			this.statusCode = statusCode;
			this.response = response;
			this.networkFailure = networkFailure;
		}
	}
}
