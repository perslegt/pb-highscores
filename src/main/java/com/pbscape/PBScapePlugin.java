package com.pbscape;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.FontID;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.JavaScriptCallback;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetConfig;
import net.runelite.api.widgets.WidgetPositionMode;
import net.runelite.api.widgets.WidgetTextAlignment;
import net.runelite.api.widgets.WidgetType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.RuneScapeProfile;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

@Slf4j
@PluginDescriptor(
	name = "PBScape"
)
public class PBScapePlugin extends Plugin
{
	private static final String PERSONAL_BEST_CONFIG_GROUP = "personalbest";
	private static final String UPLOAD_PBS = "Upload PBs";
	private static final String UPLOAD_PBS_BACKGROUND_WIDGET_NAME = "PBScape Upload PBs Background";
	private static final String UPLOAD_PBS_LABEL_WIDGET_NAME = "PBScape Upload PBs Label";
	private static final int UPLOAD_PBS_BUTTON_WIDTH = 96;
	private static final int UPLOAD_PBS_BUTTON_HEIGHT = 20;
	private static final int UPLOAD_PBS_BUTTON_X = 52;
	private static final int UPLOAD_PBS_BUTTON_Y = 17;
	private static final int UPLOAD_PBS_BUTTON_BACKGROUND = 0x33291f;
	private static final int UPLOAD_PBS_BUTTON_TEXT = 0xff981f;
	private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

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

	@Override
	protected void startUp() throws Exception
	{
		log.info("PBScape plugin started.");
	}

	@Override
	protected void shutDown() throws Exception
	{
		log.debug("PBScape stopped.");
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded widgetLoaded)
	{
		if (widgetLoaded.getGroupId() == InterfaceID.CA_OVERVIEW)
		{
			addUploadPersonalBestsButton();
		}
	}

	@Provides
	PBScapeConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PBScapeConfig.class);
	}

	private void addUploadPersonalBestsButton()
	{
		Widget frame = client.getWidget(InterfaceID.CaOverview.FRAME);
		if (frame == null)
		{
			log.debug("Combat Achievements overview frame was not available for PBScape button.");
			return;
		}

		for (Widget child : frame.getDynamicChildren())
		{
			if (UPLOAD_PBS_BACKGROUND_WIDGET_NAME.equals(child.getName()) || UPLOAD_PBS_LABEL_WIDGET_NAME.equals(child.getName()))
			{
				child.setHidden(true);
			}
		}

		Widget background = frame.createChild(-1, WidgetType.RECTANGLE);
		background.setName(UPLOAD_PBS_BACKGROUND_WIDGET_NAME);
		configureUploadButtonWidget(background);
		background.setFilled(true);
		background.setTextColor(UPLOAD_PBS_BUTTON_BACKGROUND);
		background.setOpacity(40);
		background.revalidate();

		Widget label = frame.createChild(-1, WidgetType.TEXT);
		label.setName(UPLOAD_PBS_LABEL_WIDGET_NAME);
		configureUploadButtonWidget(label);
		label.setText(UPLOAD_PBS);
		label.setFontId(FontID.PLAIN_11);
		label.setTextColor(UPLOAD_PBS_BUTTON_TEXT);
		label.setTextShadowed(true);
		label.setXTextAlignment(WidgetTextAlignment.CENTER);
		label.setYTextAlignment(WidgetTextAlignment.CENTER);
		label.revalidate();
	}

	private void configureUploadButtonWidget(Widget widget)
	{
		widget.setOriginalX(UPLOAD_PBS_BUTTON_X);
		widget.setOriginalY(UPLOAD_PBS_BUTTON_Y);
		widget.setOriginalWidth(UPLOAD_PBS_BUTTON_WIDTH);
		widget.setOriginalHeight(UPLOAD_PBS_BUTTON_HEIGHT);
		widget.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		widget.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		widget.setNoClickThrough(true);
		widget.setHasListener(true);
		widget.setClickMask(WidgetConfig.USE_WIDGET);
		widget.setAction(1, UPLOAD_PBS);
		widget.setOnOpListener((JavaScriptCallback) ev -> uploadPersonalBests());
	}

	private void uploadPersonalBests()
	{
		HttpUrl url = HttpUrl.parse(config.apiUrl().trim());
		if (url == null)
		{
			addGameMessage("PB upload API URL is invalid.");
			return;
		}

		String playerName = getPlayerName();
		if (playerName == null)
		{
			addGameMessage("Log in before uploading PBs.");
			return;
		}

		List<PersonalBestUpload> personalBests = collectPersonalBests();
		if (personalBests.isEmpty())
		{
			addGameMessage("No PBs found to upload.");
			return;
		}

		BulkPersonalBestUpload upload = new BulkPersonalBestUpload(playerName, personalBests);
		Request request = new Request.Builder()
			.url(url)
			.put(RequestBody.create(JSON, gson.toJson(upload)))
			.build();

		okHttpClient.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Unable to upload PBs.", e);
				clientThread.invoke(() -> addGameMessage("PB upload failed: " + e.getMessage()));
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (Response ignored = response)
				{
					if (!response.isSuccessful())
					{
						log.debug("PB upload failed with HTTP status {}.", response.code());
						clientThread.invoke(() -> addGameMessage("PB upload failed: HTTP " + response.code()));
						return;
					}

					log.debug("Uploaded {} PBs for {}.", personalBests.size(), playerName);
					clientThread.invoke(() -> addGameMessage("Uploaded " + personalBests.size() + " PBs."));
				}
			}
		});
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
			String bossName = formatPersonalBestName(personalBestKey);
			personalBests.add(new PersonalBestUpload(bossName, timeMillis));
			log.debug("{} PB found for upload: {} seconds / {} ms", bossName, personalBestSeconds, timeMillis);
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

	private String formatPersonalBestName(String personalBestKey)
	{
		String cleanName = personalBestKey.replaceAll("<[^>]+>", "").trim();
		String[] words = cleanName.split("\\s+");
		StringBuilder displayName = new StringBuilder();
		for (String word : words)
		{
			if (word.isEmpty())
			{
				continue;
			}

			if (displayName.length() > 0)
			{
				displayName.append(' ');
			}

			displayName.append(Character.toUpperCase(word.charAt(0)));
			if (word.length() > 1)
			{
				displayName.append(word.substring(1));
			}
		}

		return displayName.length() == 0 ? personalBestKey : displayName.toString();
	}

	private String getPlayerName()
	{
		if (client.getLocalPlayer() == null)
		{
			return null;
		}

		return client.getLocalPlayer().getName();
	}

	private void addGameMessage(String message)
	{
		client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", message, null);
	}

	private static class BulkPersonalBestUpload
	{
		private final String playerName;
		private final List<PersonalBestUpload> pbs;

		private BulkPersonalBestUpload(String playerName, List<PersonalBestUpload> pbs)
		{
			this.playerName = playerName;
			this.pbs = pbs;
		}
	}

	private static class PersonalBestUpload
	{
		private final String boss;
		private final long timeMillis;

		private PersonalBestUpload(String boss, long timeMillis)
		{
			this.boss = boss;
			this.timeMillis = timeMillis;
		}
	}
}
