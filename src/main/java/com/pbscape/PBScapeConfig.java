package com.pbscape;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("pbscape")
public interface PBScapeConfig extends Config
{
	@ConfigItem(
		position = 0,
		keyName = "apiUrl",
		name = "API URL",
		description = "The PBScape upload API endpoint"
	)
	default String apiUrl()
	{
		return "http://localhost:3000/api/pb";
	}
}
