package com.pbscape;

import com.google.gson.Gson;
import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class PBScapeSubmissionClient
{
	private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
	private static final long DUPLICATE_WINDOW_MILLIS = 30_000L;

	private final OkHttpClient httpClient;
	private final Gson gson;
	private final String submissionsUrl;
	private final Map<String, Long> recentSubmissions = new HashMap<>();

	PBScapeSubmissionClient(OkHttpClient httpClient, Gson gson, String submissionsUrl)
	{
		this.httpClient = httpClient;
		this.gson = gson;
		this.submissionsUrl = submissionsUrl;
	}

	SubmitStatus submit(String apiKey, String rsn, BossMapping.Boss boss, long durationMs, ResultHandler handler)
	{
		String trimmedKey = apiKey == null ? "" : apiKey.trim();
		if (trimmedKey.isEmpty())
		{
			return SubmitStatus.MISSING_KEY;
		}
		if (!trimmedKey.startsWith("pb_live_"))
		{
			return SubmitStatus.MALFORMED_KEY;
		}

		String fingerprint = rsn + '\n' + boss.slug + '\n' + durationMs;
		if (!reserve(fingerprint, System.currentTimeMillis()))
		{
			return SubmitStatus.DUPLICATE;
		}

		Submission payload = new Submission(rsn, boss.slug, durationMs);
		Request request = new Request.Builder()
			.url(submissionsUrl)
			.header("Authorization", "Bearer " + trimmedKey)
			.header("User-Agent", PBScapeApiConfig.USER_AGENT)
			.post(RequestBody.create(JSON, gson.toJson(payload)))
			.build();

		httpClient.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException exception)
			{
				handler.onNetworkFailure();
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (Response ignored = response)
				{
					ApiResponse body = parse(response.body());
					handler.onResponse(response.code(), body);
				}
			}
		});
		return SubmitStatus.SUBMITTED;
	}

	private synchronized boolean reserve(String fingerprint, long now)
	{
		Iterator<Long> values = recentSubmissions.values().iterator();
		while (values.hasNext())
		{
			if (now - values.next() >= DUPLICATE_WINDOW_MILLIS)
			{
				values.remove();
			}
		}
		if (recentSubmissions.containsKey(fingerprint))
		{
			return false;
		}
		recentSubmissions.put(fingerprint, now);
		return true;
	}

	private ApiResponse parse(ResponseBody body)
	{
		if (body == null)
		{
			return null;
		}
		try
		{
			return gson.fromJson(body.charStream(), ApiResponse.class);
		}
		catch (RuntimeException exception)
		{
			return null;
		}
	}

	enum SubmitStatus { SUBMITTED, MISSING_KEY, MALFORMED_KEY, DUPLICATE }

	interface ResultHandler
	{
		void onResponse(int statusCode, ApiResponse response);
		void onNetworkFailure();
	}

	static final class ApiResponse
	{
		boolean success;
		String result;
		String error;
		long durationMs;
		Long previousBestMs;
		Long currentBestMs;
	}

	private static final class Submission
	{
		private final String rsn;
		private final String bossSlug;
		private final long durationMs;

		private Submission(String rsn, String bossSlug, long durationMs)
		{
			this.rsn = rsn;
			this.bossSlug = bossSlug;
			this.durationMs = durationMs;
		}
	}
}
