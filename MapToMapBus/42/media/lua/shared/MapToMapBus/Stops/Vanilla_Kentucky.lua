-- Stops for the game's own Kentucky map. Vanilla is the one map this mod knows
-- about by name; every other map either registers stops the same way from its
-- own mod or gets one automatic stop (see MapToMapBus.ensureAutoStops).
-- Points are the town centers from each town's map.info (zoomX/zoomY);
-- riders land on the nearest open ground. All towns live in "Muldraugh, KY".
require "MapToMapBus/MapToMapBus_Core"

local KY = "Muldraugh, KY"
local ALL = { "SlowHound", "DoxsonSprint", "Megabust", "Trailwaze" }

-- lat, lon: real towns use their real coordinates; the game's invented ones
-- (Riverside, Rosewood, March Ridge, Echo Creek, Fallas Lake) a point near where
-- the map puts them. They set how long a ride to another map takes.
local stops = {
	{ "ky_muldraugh",     "Muldraugh, KY",      10618, 9795, ALL, 37.9367, -85.9919 },
	{ "ky_westpoint",     "West Point, KY",     11581, 6916, ALL, 37.9995, -85.9436 },
	{ "ky_riverside",     "Riverside, KY",       6300, 5668, { "SlowHound", "Trailwaze" }, 38.02, -85.97 },
	{ "ky_rosewood",      "Rosewood, KY",        8446, 11556, { "DoxsonSprint", "Megabust" }, 37.9, -85.97 },
	{ "ky_marchridge",    "March Ridge, KY",     9921, 12603, { "DoxsonSprint" }, 37.88, -85.94 },
	{ "ky_valleystation", "Valley Station, KY", 13056, 6031, { "Megabust", "Trailwaze" }, 38.1112, -85.87 },
	{ "ky_brandenburg",   "Brandenburg, KY",     2314, 6253, { "SlowHound" }, 37.9989, -86.1694 },
	{ "ky_irvington",     "Irvington, KY",       2729, 13797, { "Trailwaze" }, 37.8803, -86.2836 },
	{ "ky_ekron",         "Ekron, KY",           1020, 9838, { "Trailwaze" }, 37.9314, -86.1775 },
	{ "ky_echocreek",     "Echo Creek, KY",      4235, 11069, { "SlowHound" }, 37.93, -86.07 },
	{ "ky_fallaslake",    "Fallas Lake, KY",     7348, 8371, { "Megabust" }, 37.955, -86.01 },
}

for _, s in ipairs(stops) do
	MapToMapBus.addStop{ id = s[1], name = s[2], map = KY, x = s[3], y = s[4], z = 0, lines = s[5], lat = s[6], lon = s[7] }
end
