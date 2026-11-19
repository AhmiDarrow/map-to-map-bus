-- Map to Map Bus: each world its own world map.
--
-- With several worlds loaded side by side (maps moved apart so none overlap,
-- see MapToMapBus_Relocate.lua), the world map and the mini map show the world
-- the player is standing in: their edges are that world's cells. Riding to
-- another world switches them the next time the world map opens, and the mini
-- map as the player arrives. With one world loaded nothing changes.
-- Nothing here names a map: the world is whatever map folders the ground under
-- the player belongs to (with every folder linked to them by map.info lots=).

require "ISUI/Maps/ISWorldMap"
require "ISUI/Maps/ISMiniMap"

local function boxAt(character)
	local J = MapToMapBusJava
	if not (character and J and J.worldBox) then return nil end
	local ok, s = pcall(J.worldBox, character:getX(), character:getY())
	if not ok or type(s) ~= "string" or s == "" then return nil end
	local a, b, c, d = s:match("^(-?%d+),(-?%d+),(-?%d+),(-?%d+)$")
	if not a then return nil end
	return { tonumber(a), tonumber(b), tonumber(c), tonumber(d), key = s }
end

-- Frame a map panel to the player's world; keep its zoom, centre on the player.
local function frame(mapAPI, character, box)
	if not (mapAPI and box) then return false end
	local ok = pcall(function()
		if mapAPI:getMinXInSquares() == box[1] and mapAPI:getMinYInSquares() == box[2]
			and mapAPI:getMaxXInSquares() == box[3] and mapAPI:getMaxYInSquares() == box[4] then
			return
		end
		local zoom = mapAPI:getZoomF()
		mapAPI:setBoundsInSquares(box[1], box[2], box[3], box[4])
		if zoom == zoom then mapAPI:setZoom(zoom) end
		mapAPI:centerOn(character:getX(), character:getY())
	end)
	return ok
end

-- The world map: framed each time it opens (it is made once and kept).
if ISWorldMap and ISWorldMap.ShowWorldMap then
	local baseShow = ISWorldMap.ShowWorldMap
	function ISWorldMap.ShowWorldMap(playerNum, centerX, centerY, zoom)
		local r = baseShow(playerNum, centerX, centerY, zoom)
		local ui = ISWorldMap_instance
		if ui and ui.mapAPI then
			local character = ui.character or getSpecificPlayer(playerNum or 0)
			local box = boxAt(character)
			if box and ui.mtmbBox ~= box.key and frame(ui.mapAPI, character, box) then
				ui.mtmbBox = box.key
			elseif character and not (centerX and centerY) then
				-- Same world, but far from where the map was last opened (a ride within it):
				-- open on the player rather than where the map was left.
				local x, y = character:getX(), character:getY()
				local last = ui.mtmbAt
				if last and ((x - last[1]) ^ 2 + (y - last[2]) ^ 2) > 1000 * 1000 then
					pcall(function() ui.mapAPI:centerOn(x, y) end)
				end
			end
			if character then ui.mtmbAt = { character:getX(), character:getY() } end
			-- a given centre (a map item's spot) still wins
			if centerX and centerY then pcall(function() ui.mapAPI:centerOn(centerX, centerY) end) end
		end
		return r
	end
end

-- The mini map: checked every couple of seconds, framed when the player's world changes.
if ISMiniMapInner and ISMiniMapInner.prerender then
	local basePrerender = ISMiniMapInner.prerender
	function ISMiniMapInner:prerender()
		basePrerender(self)
		self.mtmbTick = (self.mtmbTick or 0) - 1
		if self.mtmbTick > 0 then return end
		self.mtmbTick = 120
		local character = getSpecificPlayer(self.playerNum or 0)
		local box = boxAt(character)
		if box and self.mtmbBox ~= box.key and frame(self.mapAPI, character, box) then
			self.mtmbBox = box.key
		end
	end
end
