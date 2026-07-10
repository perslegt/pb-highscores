package com.pbscape;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class BossMapping
{
	private static final Map<String, Boss> BOSSES;

	static
	{
		Map<String, Boss> bosses = new HashMap<>();
		add(bosses, "Alchemical Hydra", "alchemical_hydra");
		add(bosses, "Phosani's Nightmare", "phosanis_nightmare");
		add(bosses, "Yama", "yama");
		add(bosses, "Zulrah", "zulrah");
		add(bosses, "Brutus", "brutus");
		BOSSES = Collections.unmodifiableMap(bosses);
	}

	private BossMapping()
	{
	}

	static Boss fromPersonalBestKey(String personalBestKey)
	{
		return personalBestKey == null ? null : BOSSES.get(normalize(personalBestKey));
	}

	private static void add(Map<String, Boss> bosses, String displayName, String slug)
	{
		Boss boss = new Boss(displayName, slug);
		bosses.put(normalize(displayName), boss);
	}

	private static String normalize(String value)
	{
		return value.replaceAll("<[^>]+>", "")
			.trim()
			.toLowerCase(Locale.ENGLISH)
			.replace('\u2019', '\'')
			.replace('_', ' ')
			.replaceAll("\\s+", " ");
	}

	static final class Boss
	{
		final String displayName;
		final String slug;

		private Boss(String displayName, String slug)
		{
			this.displayName = displayName;
			this.slug = slug;
		}
	}
}
