package com.pbscape;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("pbscape")
public interface PBScapeConfig extends Config
{
	@ConfigItem(
		position = 0,
		keyName = "apiKey",
		name = "PBScape secret",
		description = "Create an API key on your PBScape account page and paste it here.",
		secret = true
	)
	default String apiKey()
	{
		return "";
	}
}
