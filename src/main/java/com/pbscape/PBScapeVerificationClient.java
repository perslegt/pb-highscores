package com.pbscape;

import com.google.gson.Gson;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class PBScapeVerificationClient
{
	private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

	private final OkHttpClient httpClient;
	private final Gson gson;
	private final String verificationUrl;
	private final AtomicBoolean inProgress = new AtomicBoolean();

	PBScapeVerificationClient(OkHttpClient httpClient, Gson gson, String verificationUrl)
	{
		this.httpClient = httpClient;
		this.gson = gson;
		this.verificationUrl = verificationUrl;
	}

	SubmitStatus verify(String verificationCode, String rsn, String accountHash, ResultHandler handler)
	{
		String trimmedCode = verificationCode == null ? "" : verificationCode.trim();
		if (trimmedCode.isEmpty())
		{
			return SubmitStatus.MISSING_CODE;
		}
		if (!inProgress.compareAndSet(false, true))
		{
			return SubmitStatus.IN_PROGRESS;
		}

		VerificationRequest payload = new VerificationRequest(rsn, accountHash, trimmedCode);
		Request request = new Request.Builder()
			.url(verificationUrl)
			.header("User-Agent", PBScapeApiConfig.USER_AGENT)
			.post(RequestBody.create(JSON, gson.toJson(payload)))
			.build();

		httpClient.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException exception)
			{
				inProgress.set(false);
				handler.onNetworkFailure();
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (Response ignored = response)
				{
					VerificationResponse body = parse(response.body());
					inProgress.set(false);
					handler.onResponse(response.code(), body);
				}
			}
		});
		return SubmitStatus.SUBMITTED;
	}

	private VerificationResponse parse(ResponseBody body)
	{
		if (body == null)
		{
			return null;
		}
		try
		{
			return gson.fromJson(body.charStream(), VerificationResponse.class);
		}
		catch (RuntimeException exception)
		{
			return null;
		}
	}

	enum SubmitStatus { SUBMITTED, MISSING_CODE, IN_PROGRESS }

	interface ResultHandler
	{
		void onResponse(int statusCode, VerificationResponse response);
		void onNetworkFailure();
	}

	static final class VerificationResponse
	{
		boolean success;
		String result;
		String error;
		Account account;
	}

	static final class Account
	{
		String rsn;
	}

	private static final class VerificationRequest
	{
		private final String rsn;
		private final String accountHash;
		private final String verificationCode;

		private VerificationRequest(String rsn, String accountHash, String verificationCode)
		{
			this.rsn = rsn;
			this.accountHash = accountHash;
			this.verificationCode = verificationCode;
		}
	}
}
