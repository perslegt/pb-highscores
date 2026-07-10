package com.pbscape;

import com.google.gson.Gson;
import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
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
	private final AtomicBoolean connectInProgress = new AtomicBoolean();

	PBScapeSubmissionClient(OkHttpClient httpClient, Gson gson, String submissionsUrl)
	{
		this.httpClient = httpClient;
		this.gson = gson;
		this.submissionsUrl = submissionsUrl;
	}

	SubmitStatus submit(String apiKey, String rsn, String accountHash, BossMapping.Boss boss, long durationMs, ResultHandler handler)
	{
		String trimmedKey = validKey(apiKey);
		if (trimmedKey == null)
		{
			return apiKey == null || apiKey.trim().isEmpty() ? SubmitStatus.MISSING_KEY : SubmitStatus.MALFORMED_KEY;
		}

		String fingerprint = accountHash + '\n' + boss.slug + '\n' + durationMs;
		if (!reserve(fingerprint, System.currentTimeMillis()))
		{
			return SubmitStatus.DUPLICATE;
		}

		Submission payload = new Submission(rsn, accountHash, boss.slug, durationMs);
		enqueue(trimmedKey, payload, handler, false);
		return SubmitStatus.SUBMITTED;
	}

	SubmitStatus connect(String apiKey, String rsn, String accountHash, List<PersonalBest> personalBests, ResultHandler handler)
	{
		String trimmedKey = validKey(apiKey);
		if (trimmedKey == null)
		{
			return apiKey == null || apiKey.trim().isEmpty() ? SubmitStatus.MISSING_KEY : SubmitStatus.MALFORMED_KEY;
		}
		if (!connectInProgress.compareAndSet(false, true))
		{
			return SubmitStatus.IN_PROGRESS;
		}
		enqueue(trimmedKey, new ConnectRequest(rsn, accountHash, personalBests), handler, true);
		return SubmitStatus.SUBMITTED;
	}

	private String validKey(String apiKey)
	{
		String trimmedKey = apiKey == null ? "" : apiKey.trim();
		return trimmedKey.startsWith("pb_live_") ? trimmedKey : null;
	}

	private void enqueue(String trimmedKey, Object payload, ResultHandler handler, boolean connectRequest)
	{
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
				if (connectRequest)
				{
					connectInProgress.set(false);
				}
				handler.onNetworkFailure();
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (Response ignored = response)
				{
					ApiResponse body = parse(response.body());
					if (connectRequest)
					{
						connectInProgress.set(false);
					}
					handler.onResponse(response.code(), body);
				}
			}
		});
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

	enum SubmitStatus { SUBMITTED, MISSING_KEY, MALFORMED_KEY, DUPLICATE, IN_PROGRESS }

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
		private final String accountHash;
		private final String bossSlug;
		private final long durationMs;

		private Submission(String rsn, String accountHash, String bossSlug, long durationMs)
		{
			this.rsn = rsn;
			this.accountHash = accountHash;
			this.bossSlug = bossSlug;
			this.durationMs = durationMs;
		}
	}

	static final class PersonalBest
	{
		private final String bossSlug;
		private final long durationMs;

		PersonalBest(String bossSlug, long durationMs)
		{
			this.bossSlug = bossSlug;
			this.durationMs = durationMs;
		}
	}

	private static final class ConnectRequest
	{
		private final String rsn;
		private final String accountHash;
		private final List<PersonalBest> personalBests;

		private ConnectRequest(String rsn, String accountHash, List<PersonalBest> personalBests)
		{
			this.rsn = rsn;
			this.accountHash = accountHash;
			this.personalBests = personalBests;
		}
	}
}
