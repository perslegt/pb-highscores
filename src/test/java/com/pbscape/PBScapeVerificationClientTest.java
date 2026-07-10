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

public class PBScapeVerificationClientTest
{
	private MockWebServer server;
	private PBScapeVerificationClient client;

	@Before
	public void setUp() throws IOException
	{
		server = new MockWebServer();
		server.start();
		client = new PBScapeVerificationClient(new OkHttpClient(), new Gson(),
			server.url("/api/game-accounts/verifications/complete").toString());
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
	public void blankCodeDoesNotSendARequest()
	{
		ResultCollector collector = new ResultCollector();
		assertEquals(PBScapeVerificationClient.SubmitStatus.MISSING_CODE,
			client.verify("", "Rav e", "734829104829104829", collector));
		assertEquals(PBScapeVerificationClient.SubmitStatus.MISSING_CODE,
			client.verify("   ", "Rav e", "734829104829104829", collector));
		assertEquals(0, server.getRequestCount());
	}

	@Test
	public void extractsCodeFromLocalChatCommand()
	{
		assertEquals("PB-7F3K-92QD",
			PBScapePlugin.verificationCodeFromCommand("!pbscape-verify PB-7F3K-92QD"));
		assertEquals("pb-7f3k-92qd",
			PBScapePlugin.verificationCodeFromCommand("!pbscape-verify   pb-7f3k-92qd  "));
		assertNull(PBScapePlugin.verificationCodeFromCommand("!pbscape-verify"));
		assertNull(PBScapePlugin.verificationCodeFromCommand("!pbscape-verify   "));
	}

	@Test
	public void sendsOnePostWithOnlyRsnAndVerificationCode() throws Exception
	{
		server.enqueue(success());
		ResultCollector collector = new ResultCollector();
		assertEquals(PBScapeVerificationClient.SubmitStatus.SUBMITTED,
			client.verify("  PB-7F3K-92QD  ", "Rav e", "18446744073709551614", collector));

		RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
		assertEquals("POST", request.getMethod());
		assertEquals("/api/game-accounts/verifications/complete", request.getPath());
		assertTrue(request.getHeader("Content-Type").startsWith("application/json"));
		assertNull(request.getHeader("Authorization"));
		assertFalse(request.getRequestUrl().toString().contains("PB-7F3K-92QD"));

		JsonObject json = new JsonParser().parse(request.getBody().readUtf8()).getAsJsonObject();
		assertEquals(3, json.entrySet().size());
		assertEquals("Rav e", json.get("rsn").getAsString());
		assertEquals("18446744073709551614", json.get("accountHash").getAsString());
		assertEquals("PB-7F3K-92QD", json.get("verificationCode").getAsString());
		assertFalse(json.has("userId"));
		assertFalse(json.has("gameAccountId"));
		assertFalse(json.has("apiKey"));
		assertFalse(json.has("apiSecret"));
		collector.take();
	}

	@Test
	public void convertsAccountHashToExactUnsignedDecimalString()
	{
		assertEquals("734829104829104829", PBScapePlugin.toAccountHash(734829104829104829L));
		assertEquals("9223372036854775808", PBScapePlugin.toAccountHash(Long.MIN_VALUE));
		assertNull(PBScapePlugin.toAccountHash(-1L));
		assertNull(PBScapePlugin.toAccountHash(0L));
	}

	@Test
	public void repeatedClickWhileRequestIsActiveDoesNotSendDuplicate() throws Exception
	{
		server.enqueue(success().setBodyDelay(1, TimeUnit.SECONDS));
		ResultCollector collector = new ResultCollector();
		assertEquals(PBScapeVerificationClient.SubmitStatus.SUBMITTED,
			client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector));
		assertEquals(PBScapeVerificationClient.SubmitStatus.IN_PROGRESS,
			client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector));
		collector.take();
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void requestStateResetsAfterHttpResponse() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(403)
			.setBody("{\"success\":false,\"error\":\"RSN_VERIFICATION_MISMATCH\"}"));
		server.enqueue(success());
		ResultCollector collector = new ResultCollector();
		client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector);
		assertEquals(403, collector.take().statusCode);
		assertEquals(PBScapeVerificationClient.SubmitStatus.SUBMITTED,
			client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector));
		assertEquals(200, collector.take().statusCode);
	}

	@Test
	public void networkFailureIsSafeAndResetsRequestState() throws Exception
	{
		String url = server.url("/api/game-accounts/verifications/complete").toString();
		server.shutdown();
		server = null;
		client = new PBScapeVerificationClient(new OkHttpClient(), new Gson(), url);
		ResultCollector collector = new ResultCollector();
		client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector);
		assertTrue(collector.take().networkFailure);
		assertEquals(PBScapeVerificationClient.SubmitStatus.SUBMITTED,
			client.verify("PB-7F3K-92QD", "Rav e", "734829104829104829", collector));
	}

	@Test
	public void mapsEveryVerificationErrorToSafeMessage()
	{
		assertMessage("VERIFICATION_DATA_REQUIRED", "valid verification code");
		assertMessage("INVALID_VERIFICATION_CODE", "code is invalid");
		assertMessage("VERIFICATION_EXPIRED", "has expired");
		assertMessage("VERIFICATION_ALREADY_USED", "already been used");
		assertMessage("RSN_VERIFICATION_MISMATCH", "different RuneScape account");
		assertMessage("RSN_ALREADY_LINKED", "already linked");
		assertMessage("GAME_ACCOUNT_LIMIT_REACHED", "maximum number");
		assertMessage("INVALID_RSN", "invalid RuneScape account name");
		assertMessage("ACCOUNT_HASH_REQUIRED", "could not determine");
		assertMessage("INVALID_ACCOUNT_HASH", "could not determine");
		assertMessage("ACCOUNT_HASH_MISMATCH", "does not match");
		assertMessage("ACCOUNT_HASH_ALREADY_LINKED", "linked elsewhere");
		assertMessage("ACCOUNT_REVERIFICATION_REQUIRED", "verified again");
		assertTrue(PBScapePlugin.verificationResponseMessage(429, null).contains("Too many"));
		assertTrue(PBScapePlugin.verificationResponseMessage(503, null).contains("Check your connection"));
		assertTrue(PBScapePlugin.verificationResponseMessage(200, null).contains("Check your connection"));
	}

	private void assertMessage(String error, String expectedText)
	{
		PBScapeVerificationClient.VerificationResponse response = new PBScapeVerificationClient.VerificationResponse();
		response.error = error;
		assertTrue(PBScapePlugin.verificationResponseMessage(400, response).contains(expectedText));
	}

	private static MockResponse success()
	{
		return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
			.setBody("{\"success\":true,\"result\":\"ACCOUNT_VERIFIED\",\"account\":{\"rsn\":\"Rav e\"}}");
	}

	private static final class ResultCollector implements PBScapeVerificationClient.ResultHandler
	{
		private final ArrayBlockingQueue<Result> results = new ArrayBlockingQueue<>(4);

		@Override
		public void onResponse(int statusCode, PBScapeVerificationClient.VerificationResponse response)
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
			Result result = results.poll(3, TimeUnit.SECONDS);
			if (result == null)
			{
				throw new AssertionError("Timed out waiting for verification callback");
			}
			return result;
		}
	}

	private static final class Result
	{
		private final int statusCode;
		private final PBScapeVerificationClient.VerificationResponse response;
		private final boolean networkFailure;

		private Result(int statusCode, PBScapeVerificationClient.VerificationResponse response, boolean networkFailure)
		{
			this.statusCode = statusCode;
			this.response = response;
			this.networkFailure = networkFailure;
		}
	}
}
