-- Built-in stops for SpringfieldMO's one-region metro map. Coordinates are
-- from Springfield's tools/SpringfieldBusStops.lua. Keep the same IDs so
-- existing booths and saves also work with versions that ship that file.
require "MapToMapBus/MapToMapBus_Core"

local M = MapToMapBus
local MAP = "Springfield, Missouri"

-- Park Central Square is the express hub. Battlefield is the Megabust link.
local stops = {
	{ "sgf_square",      "Springfield, MO - Park Central Square", 51728, 47579, { "SlowHound", "Trailwaze" }, 37.2089, -93.2924, { 51727, 47578, "E" }, true },
	{ "sgf_commercial",  "Springfield, MO - Commercial Street", 51943, 45219, { "SlowHound", "Trailwaze" }, 37.22987, -93.28939, { 51942, 45219, "E" } },
	{ "sgf_fairgrounds", "Springfield, MO - Ozark Empire Fairgrounds", 50796, 42976, { "SlowHound", "Trailwaze" }, 37.25029, -93.30182, { 50795, 42976, "E" } },
	{ "sgf_westport",    "Springfield, MO - Westport Park", 47422, 47850, { "SlowHound", "Trailwaze" }, 37.20696, -93.34092, { 47421, 47850, "E" } },
	{ "sgf_evangel",     "Springfield, MO - Evangel University", 53750, 45978, { "SlowHound", "Trailwaze" }, 37.22271, -93.26920, { 53749, 45977, "S" } },
	{ "sgf_massbro",     "Springfield, MO - Mass Bro Shop", 51465, 50484, { "SlowHound", "Trailwaze" }, 37.18251, -93.29595, { 51464, 50483, "S" } },
	{ "sgf_mall",        "Springfield, MO - Batterfield Mall", 53820, 52556, { "SlowHound", "Trailwaze" }, 37.16341, -93.26990, { 53819, 52555, "S" } },
	{ "sgf_battlefield", "Battlefield, MO", 45007, 58018, { "Trailwaze", "Megabust" }, 37.1156, -93.3702, { 45006, 58017, "S" } },
	{ "sgf_nixa",        "Nixa, MO",        51854, 65916, { "Trailwaze" }, 37.0434, -93.2944, { 51853, 65915, "S" } },
	{ "sgf_ozark",       "Ozark, MO",       59812, 68257, { "Trailwaze" }, 37.0209, -93.206, { 59811, 68256, "E" } },
	{ "sgf_republic",    "Republic, MO",    35234, 57755, { "SlowHound" }, 37.12, -93.4802, { 35233, 57754, "S" } },
	{ "sgf_rogersville", "Rogersville, MO", 72922, 57150, { "SlowHound" }, 37.117, -93.0558, { 72921, 57149, "S" } },
	{ "sgf_strafford",   "Strafford, MO",   67111, 40578, { "SlowHound" }, 37.2684, -93.1171, { 67110, 40577, "S" } },
	{ "sgf_willard",     "Willard, MO",     39456, 37115, { "SlowHound" }, 37.305, -93.4285, { 39455, 37114, "E" } },
}

for _, s in ipairs(stops) do
	if not M.stops[s[1]] then
		M.addStop{ id = s[1], name = s[2], map = MAP, x = s[3], y = s[4], z = 0, lines = s[5],
			lat = s[6], lon = s[7], booth = { x = s[8][1], y = s[8][2], f = s[8][3] }, hub = s[9] }
	end
end
