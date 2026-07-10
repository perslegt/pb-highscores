package com.pbscape;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.chat.ChatCommandManager;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.RuneScapeProfile;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import okhttp3.OkHttpClient;

@Slf4j
@PluginDescriptor(
	name = "PBScape"
)
public class PBScapePlugin extends Plugin
{
	private static final String PERSONAL_BEST_CONFIG_GROUP = "personalbest";
	private static final String VERIFY_ACCOUNT_COMMAND = "!pbscape-verify";
	private static final String CONNECT_COMMAND = "!pbscape-connect";

	@Inject
	private Client client;

	@Inject
	private PBScapeConfig config;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ClientThread clientThread;

	@Inject
	private OkHttpClient okHttpClient;

	@Inject
	private Gson gson;

	@Inject
	private ChatCommandManager chatCommandManager;

	private PBScapeSubmissionClient submissionClient;
	private PBScapeVerificationClient verificationClient;

	@Override
	protected void startUp() throws Exception
	{
		submissionClient = new PBScapeSubmissionClient(okHttpClient, gson, PBScapeApiConfig.SUBMISSIONS_URL);
		verificationClient = new PBScapeVerificationClient(okHttpClient, gson, PBScapeApiConfig.ACCOUNT_VERIFICATION_URL);
		chatCommandManager.registerCommand(
			VERIFY_ACCOUNT_COMMAND,
			(chatMessage, message) -> { },
			(chatInput, message) ->
			{
				verifyAccount(verificationCodeFromCommand(message));
				return true;
			}
		);
		chatCommandManager.registerCommand(
			CONNECT_COMMAND,
			(chatMessage, message) -> { },
			(chatInput, message) ->
			{
				uploadPersonalBests();
				return true;
			}
		);
		log.info("PBScape plugin started.");
	}

	@Override
	protected void shutDown() throws Exception
	{
		chatCommandManager.unregisterCommand(VERIFY_ACCOUNT_COMMAND);
		chatCommandManager.unregisterCommand(CONNECT_COMMAND);
		log.debug("PBScape stopped.");
	}

	@Provides
	PBScapeConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PBScapeConfig.class);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!PERSONAL_BEST_CONFIG_GROUP.equals(event.getGroup()) || event.getNewValue() == null)
		{
			return;
		}

		String activeProfileKey = getUploadProfileKey();
		if (activeProfileKey == null || event.getProfile() == null || !activeProfileKey.equals(event.getProfile()))
		{
			log.debug("Ignoring a personal-best change outside the active RuneScape profile.");
			return;
		}

		Long durationMs = parsePersonalBestDuration(event.getNewValue());
		if (durationMs == null)
		{
			log.debug("Ignoring a personal-best change without a valid positive duration.");
			return;
		}

		BossMapping.Boss boss = BossMapping.fromPersonalBestKey(event.getKey());
		if (boss == null)
		{
			log.debug("Ignoring a personal-best change that is not enabled for PBScape uploads.");
			return;
		}

		ActiveAccount account = getActiveAccount();
		if (account == null)
		{
			log.debug("Ignoring a personal-best change because the active RuneScape account identity is unavailable.");
			addGameMessage("RuneLite could not determine the active account. Log in and try again.");
			return;
		}

		submitPersonalBest(account, new PersonalBestUpload(boss, durationMs));
	}

	private void verifyAccount(String verificationCode)
	{
		if (verificationCode == null)
		{
			addGameMessage("Enter a verification code using " + VERIFY_ACCOUNT_COMMAND + " PB-XXXX-XXXX.");
			return;
		}

		ActiveAccount account = getActiveAccount();
		if (account == null)
		{
			addGameMessage("RuneLite could not determine the active account. Log in and try again.");
			return;
		}

		PBScapeVerificationClient.SubmitStatus status = verificationClient.verify(
			verificationCode, account.rsn, account.accountHash, new VerificationResultHandler(account.rsn));
		if (status == PBScapeVerificationClient.SubmitStatus.MISSING_CODE)
		{
			addGameMessage("Enter the verification code from the PBScape website.");
		}
		else if (status == PBScapeVerificationClient.SubmitStatus.IN_PROGRESS)
		{
			addGameMessage("Account verification is already in progress.");
		}
		else
		{
			log.debug("Submitting PBScape account verification request.");
		}
	}

	static String verificationCodeFromCommand(String message)
	{
		if (message == null)
		{
			return null;
		}
		int separator = message.indexOf(' ');
		if (separator < 0)
		{
			return null;
		}
		String code = message.substring(separator + 1).trim();
		return code.isEmpty() ? null : code;
	}

	private void uploadPersonalBests()
	{
		ActiveAccount account = getActiveAccount();
		if (account == null)
		{
			addGameMessage("RuneLite could not determine the active account. Log in and try again.");
			return;
		}

		List<PersonalBestUpload> personalBests = collectPersonalBests();
		List<PBScapeSubmissionClient.PersonalBest> connectPersonalBests = new ArrayList<>();
		for (PersonalBestUpload personalBest : personalBests)
		{
			connectPersonalBests.add(new PBScapeSubmissionClient.PersonalBest(
				personalBest.boss.slug, personalBest.durationMs));
		}
		PBScapeSubmissionClient.SubmitStatus status = submissionClient.connect(
			config.apiKey(), account.rsn, account.accountHash, connectPersonalBests, new ConnectResultHandler());
		if (status == PBScapeSubmissionClient.SubmitStatus.MISSING_KEY)
		{
			addGameMessage("Add your PBScape secret in the plugin settings before connecting.");
		}
		else if (status == PBScapeSubmissionClient.SubmitStatus.MALFORMED_KEY)
		{
			addGameMessage("The configured PBScape secret is invalid.");
		}
		else if (status == PBScapeSubmissionClient.SubmitStatus.IN_PROGRESS)
		{
			addGameMessage("PBScape connection is already in progress.");
		}
		else
		{
			log.debug("Submitting PBScape connect request with {} personal bests.", connectPersonalBests.size());
		}
	}

	private PBScapeSubmissionClient.SubmitStatus submitPersonalBest(ActiveAccount account, PersonalBestUpload personalBest)
	{
		PBScapeSubmissionClient.SubmitStatus status = submissionClient.submit(
			config.apiKey(),
			account.rsn,
			account.accountHash,
			personalBest.boss,
			personalBest.durationMs,
			new SubmissionResultHandler(personalBest.boss)
		);
		if (status == PBScapeSubmissionClient.SubmitStatus.SUBMITTED)
		{
			log.debug("Submitting PB to PBScape for boss {}.", personalBest.boss.slug);
		}
		else if (status == PBScapeSubmissionClient.SubmitStatus.MISSING_KEY)
		{
			addGameMessage("Add your PBScape secret in the plugin settings before uploading PBs.");
		}
		else if (status == PBScapeSubmissionClient.SubmitStatus.MALFORMED_KEY)
		{
			addGameMessage("The configured PBScape secret is invalid.");
		}
		return status;
	}

	static Long parsePersonalBestDuration(String value)
	{
		try
		{
			double seconds = Double.parseDouble(value);
			if (!Double.isFinite(seconds) || seconds <= 0)
			{
				return null;
			}
			return Math.round(seconds * 1_000);
		}
		catch (NumberFormatException exception)
		{
			return null;
		}
	}

	private List<PersonalBestUpload> collectPersonalBests()
	{
		String profileKey = getUploadProfileKey();
		if (profileKey == null)
		{
			log.debug("No RuneScape profile key available for PB upload.");
			return new ArrayList<>();
		}

		List<PersonalBestUpload> personalBests = new ArrayList<>();
		for (String personalBestKey : configManager.getRSProfileConfigurationKeys(PERSONAL_BEST_CONFIG_GROUP, profileKey, ""))
		{
			Double personalBestSeconds = configManager.getConfiguration(
				PERSONAL_BEST_CONFIG_GROUP,
				profileKey,
				personalBestKey,
				double.class
			);

			if (personalBestSeconds == null || personalBestSeconds == 0)
			{
				continue;
			}

			long timeMillis = Math.round(personalBestSeconds * 1000);
			BossMapping.Boss boss = BossMapping.fromPersonalBestKey(personalBestKey);
			if (boss == null)
			{
				log.debug("Skipping a PB that is not enabled for PBScape uploads.");
				continue;
			}
			personalBests.add(new PersonalBestUpload(boss, timeMillis));
			log.debug("PB found for upload for boss {}: {} ms.", boss.slug, timeMillis);
		}

		return personalBests;
	}

	private String getUploadProfileKey()
	{
		String rsProfileKey = configManager.getRSProfileKey();
		if (rsProfileKey != null)
		{
			return rsProfileKey;
		}

		String playerName = getPlayerName();
		if (playerName == null)
		{
			return null;
		}

		for (RuneScapeProfile profile : configManager.getRSProfiles())
		{
			if (playerName.equals(profile.getDisplayName()))
			{
				log.debug("Using RS profile '{}' matched by display name '{}'.", profile.getKey(), playerName);
				return profile.getKey();
			}
		}

		return null;
	}

	private String getPlayerName()
	{
		if (client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null)
		{
			return null;
		}

		String name = client.getLocalPlayer().getName();
		if (name == null || name.trim().isEmpty())
		{
			return null;
		}
		return name.trim();
	}

	private ActiveAccount getActiveAccount()
	{
		String playerName = getPlayerName();
		if (playerName == null)
		{
			return null;
		}
		long accountHash = client.getAccountHash();
		String unsignedAccountHash = toAccountHash(accountHash);
		if (unsignedAccountHash == null)
		{
			return null;
		}
		return new ActiveAccount(playerName, unsignedAccountHash);
	}

	static String toAccountHash(long accountHash)
	{
		return accountHash == -1L || accountHash == 0L ? null : Long.toUnsignedString(accountHash);
	}

	private void addGameMessage(String message)
	{
		client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "PBScape: " + message, null);
	}

	private final class SubmissionResultHandler implements PBScapeSubmissionClient.ResultHandler
	{
		private final BossMapping.Boss boss;

		private SubmissionResultHandler(BossMapping.Boss boss)
		{
			this.boss = boss;
		}

		@Override
		public void onResponse(int statusCode, PBScapeSubmissionClient.ApiResponse response)
		{
			clientThread.invoke(() -> handleResponse(statusCode, response, boss));
		}

		@Override
		public void onNetworkFailure()
		{
			log.debug("PBScape request for boss {} failed due to network error.", boss.slug);
			clientThread.invoke(() -> addGameMessage("Could not connect to the server."));
		}
	}

	private final class VerificationResultHandler implements PBScapeVerificationClient.ResultHandler
	{
		private final String playerName;

		private VerificationResultHandler(String playerName)
		{
			this.playerName = playerName;
		}

		@Override
		public void onResponse(int statusCode, PBScapeVerificationClient.VerificationResponse response)
		{
			String error = response == null ? null : response.error;
			log.debug("PBScape verification completed with HTTP {} and result {}.", statusCode,
				error == null ? "none" : error);
			clientThread.invoke(() -> handleVerificationResponse(statusCode, response, playerName));
		}

		@Override
		public void onNetworkFailure()
		{
			log.debug("PBScape account verification failed due to network error.");
			clientThread.invoke(() -> addGameMessage("Account verification failed. Check your connection and try again."));
		}
	}

	private final class ConnectResultHandler implements PBScapeSubmissionClient.ResultHandler
	{
		@Override
		public void onResponse(int statusCode, PBScapeSubmissionClient.ApiResponse response)
		{
			String error = response == null ? null : response.error;
			log.debug("PBScape connect request completed with HTTP {} and result {}.", statusCode,
				error == null ? "none" : error);
			clientThread.invoke(() ->
			{
				if (statusCode >= 200 && statusCode < 300)
				{
					addGameMessage("Connected. Your personal bests were sent to PBScape.");
					return;
				}
				String identityMessage = accountIdentityErrorMessage(error);
				addGameMessage(identityMessage == null
					? "PBScape connection failed. Check your connection and try again."
					: identityMessage);
			});
		}

		@Override
		public void onNetworkFailure()
		{
			log.debug("PBScape connect request failed due to network error.");
			clientThread.invoke(() -> addGameMessage("PBScape connection failed. Check your connection and try again."));
		}
	}

	private void handleVerificationResponse(int statusCode,
		PBScapeVerificationClient.VerificationResponse response, String playerName)
	{
		if (statusCode >= 200 && statusCode < 300
			&& response != null
			&& response.success
			&& "ACCOUNT_VERIFIED".equals(response.result))
		{
			addGameMessage(playerName + " was successfully linked to your PBScape account.");
			return;
		}
		addGameMessage(verificationResponseMessage(statusCode, response));
	}

	static String verificationResponseMessage(int statusCode,
		PBScapeVerificationClient.VerificationResponse response)
	{
		if (statusCode == 429)
		{
			return "Too many verification attempts. Try again later.";
		}
		String error = response == null ? null : response.error;
		String identityMessage = accountIdentityErrorMessage(error);
		if (identityMessage != null)
		{
			return identityMessage;
		}
		if (error != null)
		{
			switch (error)
			{
				case "VERIFICATION_DATA_REQUIRED":
					return "Enter a valid verification code and make sure you are logged in.";
				case "INVALID_VERIFICATION_CODE":
					return "The verification code is invalid.";
				case "VERIFICATION_EXPIRED":
					return "This verification code has expired. Generate a new code on the website.";
				case "VERIFICATION_ALREADY_USED":
					return "This verification code has already been used.";
				case "RSN_VERIFICATION_MISMATCH":
					return "You are logged in as a different RuneScape account than the one being verified.";
				case "RSN_ALREADY_LINKED":
					return "This RuneScape account is already linked to a PBScape account.";
				case "GAME_ACCOUNT_LIMIT_REACHED":
					return "The PBScape account has reached the maximum number of linked RuneScape accounts.";
				case "INVALID_RSN":
					return "RuneLite returned an invalid RuneScape account name.";
				default:
					break;
			}
		}
		return "Account verification failed. Check your connection and try again.";
	}

	private static String accountIdentityErrorMessage(String error)
	{
		if (error == null)
		{
			return null;
		}
		switch (error)
		{
			case "ACCOUNT_HASH_REQUIRED":
			case "INVALID_ACCOUNT_HASH":
				return "RuneLite could not determine the active account. Log in and try again.";
			case "ACCOUNT_HASH_MISMATCH":
				return "This RuneScape account does not match the configured PBScape secret.";
			case "ACCOUNT_HASH_ALREADY_LINKED":
				return "This RuneScape account is already linked elsewhere on PBScape.";
			case "ACCOUNT_REVERIFICATION_REQUIRED":
				return "This account must be verified again on the PBScape website.";
			case "RSN_ALREADY_LINKED":
				return "Your new RuneScape name is already linked to another PBScape account.";
			default:
				return null;
		}
	}

	private void handleResponse(int statusCode, PBScapeSubmissionClient.ApiResponse response, BossMapping.Boss boss)
	{
		String message = responseMessage(statusCode, response, boss);
		if (message != null)
		{
			addGameMessage(message);
		}
	}

	static String responseMessage(int statusCode, PBScapeSubmissionClient.ApiResponse response, BossMapping.Boss boss)
	{
		if (statusCode >= 200 && statusCode < 300 && response != null && response.success)
		{
			if ("FIRST_PERSONAL_BEST".equals(response.result))
			{
				return "First " + boss.displayName + " PB uploaded: " + formatDuration(response.durationMs);
			}
			if ("NEW_PERSONAL_BEST".equals(response.result))
			{
				return "New " + boss.displayName + " PB uploaded: " + formatDuration(response.durationMs);
			}
			return null;
		}

		String identityMessage = accountIdentityErrorMessage(response == null ? null : response.error);
		if (identityMessage != null)
		{
			return boss.displayName + ": " + identityMessage;
		}

		String bossPrefix = boss.displayName + ": ";
		switch (statusCode)
		{
			case 401:
				return bossPrefix + "Your API key is invalid or revoked. Create a new key on the PBScape website.";
			case 403:
				return bossPrefix + "This RuneScape account is not linked to your PBScape account.";
			case 404:
				return bossPrefix + "This boss is not supported.";
			case 422:
				return bossPrefix + "Uploads for this boss are currently disabled.";
			case 429:
				return bossPrefix + "Too many requests. The upload will be skipped for now.";
			default:
				if (statusCode >= 500)
				{
					return bossPrefix + "The server could not process this PB.";
				}
				return bossPrefix + "The PB could not be uploaded.";
		}
	}

	static String formatDuration(long durationMs)
	{
		long hours = durationMs / 3_600_000;
		long minutes = durationMs / 60_000 % 60;
		long seconds = durationMs / 1_000 % 60;
		long millis = durationMs % 1_000;
		if (hours > 0)
		{
			return String.format("%d:%02d:%02d", hours, minutes, seconds) + formatMilliseconds(millis);
		}
		if (minutes > 0)
		{
			return String.format("%d:%02d", minutes, seconds) + formatMilliseconds(millis);
		}
		if (seconds > 0)
		{
			return seconds + formatMilliseconds(millis);
		}
		return durationMs + " ms";
	}

	private static String formatMilliseconds(long millis)
	{
		if (millis == 0)
		{
			return "";
		}
		String fraction = String.format("%03d", millis).replaceFirst("0+$", "");
		return "." + fraction;
	}

	private static class PersonalBestUpload
	{
		private final BossMapping.Boss boss;
		private final long durationMs;

		private PersonalBestUpload(BossMapping.Boss boss, long durationMs)
		{
			this.boss = boss;
			this.durationMs = durationMs;
		}
	}

	private static final class ActiveAccount
	{
		private final String rsn;
		private final String accountHash;

		private ActiveAccount(String rsn, String accountHash)
		{
			this.rsn = rsn;
			this.accountHash = accountHash;
		}
	}
}
