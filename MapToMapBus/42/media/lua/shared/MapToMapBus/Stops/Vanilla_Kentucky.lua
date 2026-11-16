-- Stops for the game's own Kentucky map. Vanilla is the one map this mod knows
-- about by name; every other map either registers stops the same way from its
-- own mod or gets one automatic stop (see MapToMapBus.ensureAutoStops).
-- Points are the town centers from each town's map.info (zoomX/zoomY);
-- riders land on the nearest open ground. All towns live in "Muldraugh, KY".
require "MapToMapBus/MapToMapBus_Core"

local KY = "Muldraugh, KY"
local ALL = { "SlowHound", "DoxsonSprint", "Megabust", "Trailwaze" }

local stops = {
	{ "ky_muldraugh",     "Muldraugh, KY",      10618, 9795, ALL },
	{ "ky_westpoint",     "West Point, KY",     11581, 6916, ALL },
	{ "ky_riverside",     "Riverside, KY",       6300, 5668, { "SlowHound", "Trailwaze" } },
	{ "ky_rosewood",      "Rosewood, KY",        8446, 11556, { "DoxsonSprint", "Megabust" } },
	{ "ky_marchridge",    "March Ridge, KY",     9921, 12603, { "DoxsonSprint" } },
	{ "ky_valleystation", "Valley Station, KY", 13056, 6031, { "Megabust", "Trailwaze" } },
	{ "ky_brandenburg",   "Brandenburg, KY",     2314, 6253, { "SlowHound" } },
	{ "ky_irvington",     "Irvington, KY",       2729, 13797, { "Trailwaze" } },
	{ "ky_ekron",         "Ekron, KY",           1020, 9838, { "Trailwaze" } },
	{ "ky_echocreek",     "Echo Creek, KY",      4235, 11069, { "SlowHound" } },
	{ "ky_fallaslake",    "Fallas Lake, KY",     7348, 8371, { "Megabust" } },
}

for _, s in ipairs(stops) do
	MapToMapBus.addStop{ id = s[1], name = s[2], map = KY, x = s[3], y = s[4], z = 0, lines = s[5] }
end
