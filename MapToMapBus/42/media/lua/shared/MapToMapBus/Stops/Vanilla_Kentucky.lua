-- Stops for the game's Kentucky map.
-- Stops cover town centres and outlying neighborhoods. Booth sites were checked
-- against the map using tools/review_stops.py: booth and kerb on a sidewalk or
-- open ground, never in the road; the bus bay on the street beside it. The
-- stop's x, y is the booth's kerb. All towns live in "Muldraugh, KY".
require "MapToMapBus/MapToMapBus_Core"

local KY = "Muldraugh, KY"

-- Routes: Louisville is the hub, where Doxson Sprint (the express) leaves for
-- other maps' hubs. Slow Hound serves the eastern towns, Trailwaze the western
-- ones, both from Louisville. Megabust, the cheap link, leaves from Muldraugh.
-- lat, lon: real towns use their real coordinates; the game's invented ones
-- (Riverside, Rosewood, March Ridge, Echo Creek, Fallas Lake) a point near where
-- the map puts them. They set how long a ride to another map takes.
local stops = {
	{ "ky_muldraugh",     "Muldraugh, KY",      10624, 9885, { "SlowHound", "Megabust" }, 37.9367, -85.9919, { 10623, 9884, "E" } },
	{ "ky_westpoint",     "West Point, KY",     11353, 6757, { "SlowHound" }, 37.9995, -85.9436, { 11352, 6756, "S" } },
	{ "ky_riverside",     "Riverside, KY",       6488, 5321, { "Trailwaze" }, 38.02, -85.97, { 6487, 5320, "S" } },
	{ "ky_rosewood",      "Rosewood, KY",        8098, 11617, { "SlowHound" }, 37.9, -85.97, { 8097, 11616, "E" } },
	{ "ky_marchridge",    "March Ridge, KY",     10036, 12692, { "SlowHound" }, 37.88, -85.94, { 10035, 12691, "S" } },
	{ "ky_valleystation", "Valley Station, KY", 12595, 5348, { "SlowHound" }, 38.1112, -85.87, { 12594, 5347, "S" } },
	{ "ky_brandenburg",   "Brandenburg, KY",     2075, 6031, { "Trailwaze" }, 37.9989, -86.1694, { 2074, 6030, "E" } },
	{ "ky_irvington",     "Irvington, KY",       2267, 14293, { "Trailwaze" }, 37.8803, -86.2836, { 2266, 14292, "S" } },
	{ "ky_ekron",         "Ekron, KY",           747, 9861, { "Trailwaze" }, 37.9314, -86.1775, { 746, 9860, "S" } },
	{ "ky_echocreek",     "Echo Creek, KY",      3693, 10920, { "Trailwaze" }, 37.93, -86.07, { 3692, 10919, "S" } },
	{ "ky_fallaslake",    "Fallas Lake, KY",     7272, 8406, { "Trailwaze" }, 37.955, -86.01, { 7271, 8405, "E" } },
	{ "ky_louisville",    "Louisville, KY",     12640, 1949, { "SlowHound", "Trailwaze" }, 38.2527, -85.7585, { 12639, 1948, "S" }, true },
	{ "ky_muldraugh_north", "Muldraugh North, KY",       10604, 9437, { "SlowHound" }, 37.9367, -85.9919, { 10603, 9437, "E" } },
	{ "ky_westpoint_west", "West Point West, KY",        11000, 6895, { "SlowHound" }, 37.9995, -85.9436, { 10999, 6894, "S" } },
	{ "ky_riverside_west", "Riverside West, KY",          6155, 5395, { "Trailwaze" }, 38.02, -85.97, { 6154, 5394, "S" } },
	{ "ky_rosewood_north", "Rosewood North, KY",          8044, 11371, { "SlowHound" }, 37.9, -85.97, { 8043, 11371, "E" } },
	{ "ky_louisville_south", "Louisville South, KY",     12570, 3725, { "SlowHound", "Trailwaze" }, 38.2527, -85.7585, { 12569, 3725, "E" } },
	{ "ky_louisville_east", "Louisville East, KY",       13492, 1659, { "SlowHound", "Trailwaze" }, 38.2527, -85.7585, { 13491, 1658, "S" } },
	{ "ky_valleystation_east", "Valley Station East, KY", 13050, 5360, { "SlowHound" }, 38.1112, -85.87, { 13049, 5359, "S" } },
}

for _, s in ipairs(stops) do
	MapToMapBus.addStop{ id = s[1], name = s[2], map = KY, x = s[3], y = s[4], z = 0, lines = s[5], lat = s[6], lon = s[7],
		booth = s[8] and { x = s[8][1], y = s[8][2], f = s[8][3] }, hub = s[9] }
end
